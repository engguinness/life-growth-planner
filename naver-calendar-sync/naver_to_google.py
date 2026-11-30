"""네이버 캘린더 → 구글 캘린더 단방향 동기화.

네이버(CalDAV)에서 일정을 읽어 구글 캘린더의 전용 캘린더에 생성/수정/삭제합니다.
네이버 쪽은 읽기만 하므로 공유 캘린더 원본은 절대 바뀌지 않습니다.

사용법:
    python naver_to_google.py --mode list      # 네이버 캘린더 목록만 확인
    python naver_to_google.py --mode dry-run   # 무엇이 바뀔지 미리보기 (구글에 안 씀)
    python naver_to_google.py --mode sync      # 실제 동기화
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import sys
from pathlib import Path
from zoneinfo import ZoneInfo

KST = ZoneInfo("Asia/Seoul")
NAVER_CALDAV_URL = "https://caldav.calendar.naver.com/"
SOURCE_TAG = "naver-sync"


# ---------------------------------------------------------------- 설정
def load_dotenv(path: Path) -> None:
    """같은 폴더의 .env 파일을 읽어 환경변수로 등록 (PC에서 실행할 때용)."""
    if not path.exists():
        return
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        os.environ.setdefault(key.strip(), value.strip().strip('"').strip("'"))


def env(name: str, default: str | None = None, required: bool = False) -> str:
    value = os.environ.get(name, default)
    if required and not value:
        sys.exit(f"[설정 오류] {name} 값이 비어 있습니다. README의 설정 단계를 확인하세요.")
    return value or ""


# ---------------------------------------------------------------- 네이버
def connect_naver():
    import caldav

    client = caldav.DAVClient(
        url=NAVER_CALDAV_URL,
        username=env("NAVER_ID", required=True),
        password=env("NAVER_APP_PASSWORD", required=True),
    )
    return client.principal().calendars()


def calendar_name(cal) -> str:
    try:
        return cal.get_display_name() or str(cal.url)
    except Exception:
        return getattr(cal, "name", None) or str(cal.url)


def select_calendars(calendars, wanted: str):
    names = [n.strip() for n in wanted.split(",") if n.strip()]
    if not names:
        return calendars
    picked = [c for c in calendars if calendar_name(c) in names]
    missing = set(names) - {calendar_name(c) for c in picked}
    if missing:
        print(f"[주의] 네이버에서 찾지 못한 캘린더: {', '.join(sorted(missing))}")
    return picked


def fetch_vevents(cal, start: dt.datetime, end: dt.datetime):
    """기간 안의 일정을 반복 일정까지 펼쳐서 VEVENT 단위로 돌려줌."""
    results = cal.search(start=start, end=end, event=True, expand=True)
    for obj in results:
        for ve in obj.icalendar_instance.walk("VEVENT"):
            yield ve


# ---------------------------------------------------------------- 변환
def _is_all_day(value) -> bool:
    return isinstance(value, dt.date) and not isinstance(value, dt.datetime)


def _as_kst(value: dt.datetime) -> dt.datetime:
    if value.tzinfo is None:
        value = value.replace(tzinfo=KST)
    return value.astimezone(KST)


def _google_time(value, all_day: bool) -> dict:
    if all_day:
        if isinstance(value, dt.datetime):
            value = _as_kst(value).date()
        return {"date": value.isoformat()}
    if _is_all_day(value):
        value = dt.datetime.combine(value, dt.time(), KST)
    return {"dateTime": _as_kst(value).isoformat(), "timeZone": "Asia/Seoul"}


def _text(ve, field: str) -> str:
    value = ve.get(field)
    return str(value).strip() if value is not None else ""


def vevent_to_google(ve, cal_label: str, prefix: str) -> tuple[str, dict] | None:
    if _text(ve, "STATUS").upper() == "CANCELLED" or "DTSTART" not in ve:
        return None

    start = ve.decoded("DTSTART")
    all_day = _is_all_day(start)
    if "DTEND" in ve:
        end = ve.decoded("DTEND")
    elif "DURATION" in ve:
        end = start + ve.decoded("DURATION")
    else:
        end = start + dt.timedelta(days=1) if all_day else start

    uid = _text(ve, "UID") or f"no-uid-{_text(ve, 'SUMMARY')}"
    rid = ve.get("RECURRENCE-ID")
    key = f"{cal_label}|{uid}"
    if rid is not None:
        key += f"|{rid.to_ical().decode()}"

    summary = _text(ve, "SUMMARY") or "(제목 없음)"
    body = {
        "summary": f"{prefix}{summary}",
        "description": _text(ve, "DESCRIPTION"),
        "location": _text(ve, "LOCATION"),
        "start": _google_time(start, all_day),
        "end": _google_time(end, all_day),
        "extendedProperties": {
            "private": {"source": SOURCE_TAG, "naverKey": key[:1000], "naverCalendar": cal_label[:200]}
        },
    }
    return key, body


def event_id_for(key: str) -> str:
    # 구글 이벤트 ID 규칙(0-9, a-v)에 맞도록 16진수 해시 사용 → 같은 일정은 항상 같은 ID
    return "nv" + hashlib.sha1(key.encode("utf-8")).hexdigest()


def _same(existing: dict, body: dict) -> bool:
    def norm_time(t: dict) -> str:
        if "date" in t:
            return t["date"]
        return dt.datetime.fromisoformat(t["dateTime"].replace("Z", "+00:00")).astimezone(KST).isoformat()

    if existing.get("status") == "cancelled":
        return False
    for field in ("summary", "description", "location"):
        if (existing.get(field) or "") != (body.get(field) or ""):
            return False
    try:
        return norm_time(existing["start"]) == norm_time(body["start"]) and norm_time(
            existing["end"]
        ) == norm_time(body["end"])
    except (KeyError, ValueError):
        return False


# ---------------------------------------------------------------- 구글
def shown(title: str) -> str:
    """GitHub Actions 로그(공개 저장소면 누구나 볼 수 있음)에는 일정 제목을 남기지 않음."""
    if os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("SHOW_TITLES") != "true":
        return "(제목 숨김)"
    return title


def connect_google():
    from google.oauth2 import service_account
    from googleapiclient.discovery import build

    raw = env("GOOGLE_SERVICE_ACCOUNT_JSON")
    path = env("GOOGLE_SERVICE_ACCOUNT_FILE")
    scopes = ["https://www.googleapis.com/auth/calendar"]
    if raw:
        creds = service_account.Credentials.from_service_account_info(json.loads(raw), scopes=scopes)
    elif path:
        creds = service_account.Credentials.from_service_account_file(path, scopes=scopes)
    else:
        sys.exit("[설정 오류] GOOGLE_SERVICE_ACCOUNT_JSON 또는 GOOGLE_SERVICE_ACCOUNT_FILE 이 필요합니다.")
    return build("calendar", "v3", credentials=creds, cache_discovery=False)


def existing_synced_events(svc, cal_id: str, start: dt.datetime, end: dt.datetime) -> dict[str, dict]:
    found: dict[str, dict] = {}
    page = None
    while True:
        resp = (
            svc.events()
            .list(
                calendarId=cal_id,
                timeMin=start.isoformat(),
                timeMax=end.isoformat(),
                privateExtendedProperty=f"source={SOURCE_TAG}",
                showDeleted=True,
                singleEvents=True,
                maxResults=2500,
                pageToken=page,
            )
            .execute()
        )
        for ev in resp.get("items", []):
            found[ev["id"]] = ev
        page = resp.get("nextPageToken")
        if not page:
            return found


# ---------------------------------------------------------------- 실행
def run(mode: str) -> None:
    load_dotenv(Path(__file__).with_name(".env"))

    print("네이버 캘린더에 접속하는 중…")
    calendars = connect_naver()
    print(f"네이버 캘린더 {len(calendars)}개 발견:")
    for c in calendars:
        print(f"  - {calendar_name(c)}")
    if mode == "list":
        print("\n동기화할 캘린더만 고르려면 NAVER_CALENDARS 에 위 이름을 쉼표로 적으세요.")
        return

    targets = select_calendars(calendars, env("NAVER_CALENDARS"))
    days_back = int(env("DAYS_BACK", "30"))
    days_ahead = int(env("DAYS_AHEAD", "180"))
    prefix = env("SUMMARY_PREFIX")
    now = dt.datetime.now(KST)
    start = (now - dt.timedelta(days=days_back)).replace(hour=0, minute=0, second=0, microsecond=0)
    end = (now + dt.timedelta(days=days_ahead)).replace(hour=0, minute=0, second=0, microsecond=0)
    print(f"\n기간: {start:%Y-%m-%d} ~ {end:%Y-%m-%d}")

    wanted: dict[str, dict] = {}
    for cal in targets:
        label = calendar_name(cal)
        count = 0
        for ve in fetch_vevents(cal, start, end):
            converted = vevent_to_google(ve, label, prefix)
            if not converted:
                continue
            key, body = converted
            eid = event_id_for(key)
            if eid in wanted:  # 같은 키가 겹치면 시작 시각으로 구분
                eid = event_id_for(key + "|" + json.dumps(body["start"], sort_keys=True))
            wanted[eid] = body
            count += 1
        print(f"  [{label}] 일정 {count}건 읽음")

    cal_id = env("GOOGLE_CALENDAR_ID", required=True)
    svc = connect_google()
    existing = existing_synced_events(svc, cal_id, start, end)
    dry = mode == "dry-run"
    created = updated = deleted = unchanged = failed = 0

    from googleapiclient.errors import HttpError

    for eid, body in wanted.items():
        old = existing.get(eid)
        try:
            if old is None:
                if not dry:
                    try:
                        svc.events().insert(calendarId=cal_id, body={**body, "id": eid}).execute()
                    except HttpError as e:
                        if e.resp.status != 409:  # 409 = 예전에 지운 같은 ID → 되살리기
                            raise
                        svc.events().update(
                            calendarId=cal_id, eventId=eid, body={**body, "status": "confirmed"}
                        ).execute()
                created += 1
                print(f"  + 추가: {shown(body['summary'])}")
            elif _same(old, body):
                unchanged += 1
            else:
                if not dry:
                    svc.events().update(
                        calendarId=cal_id, eventId=eid, body={**body, "status": "confirmed"}
                    ).execute()
                updated += 1
                print(f"  ~ 수정: {shown(body['summary'])}")
        except HttpError as e:
            failed += 1
            print(f"  ! 실패: {shown(body['summary'])} ({e.resp.status})")

    for eid, old in existing.items():
        if eid in wanted or old.get("status") == "cancelled":
            continue
        try:
            if not dry:
                svc.events().delete(calendarId=cal_id, eventId=eid).execute()
            deleted += 1
            print(f"  - 삭제: {shown(old.get('summary', ''))}")
        except HttpError as e:
            failed += 1
            print(f"  ! 삭제 실패: {shown(old.get('summary', ''))} ({e.resp.status})")

    label = "미리보기 결과" if dry else "동기화 완료"
    print(
        f"\n{label}: 추가 {created} · 수정 {updated} · 삭제 {deleted} · 변경없음 {unchanged}"
        + (f" · 실패 {failed}" if failed else "")
    )
    if failed:
        sys.exit(1)


def main() -> None:
    parser = argparse.ArgumentParser(description="네이버 캘린더 → 구글 캘린더 동기화")
    parser.add_argument("--mode", choices=["sync", "list", "dry-run"], default="sync")
    run(parser.parse_args().mode)


if __name__ == "__main__":
    main()
