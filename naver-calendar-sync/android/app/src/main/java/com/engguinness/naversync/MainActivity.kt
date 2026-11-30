package com.engguinness.naversync

import android.Manifest
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var engine: SyncEngine
    private lateinit var idInput: EditText
    private lateinit var pwInput: EditText
    private lateinit var naverBox: LinearLayout
    private lateinit var targetSpinner: Spinner
    private lateinit var syncButton: Button
    private lateinit var logView: TextView
    private lateinit var loadButton: Button
    private lateinit var loadStatus: TextView
    private lateinit var syncStatus: TextView
    private var deviceCalendars: List<DeviceCalendar> = emptyList()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 15f, bold: Boolean = true) = TextView(this).apply {
        this.text = text
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun hint(text: String) = TextView(this).apply {
        this.text = text; textSize = 12.5f; setTextColor(Color.GRAY)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        engine = SyncEngine(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(32))
        }

        root.addView(label("1. 네이버 계정"))
        idInput = EditText(this).apply { hint = "네이버 아이디"; setSingleLine(); setText(prefs.naverId) }
        pwInput = EditText(this).apply {
            hint = "네이버 앱 비밀번호 (로그인 비밀번호 아님)"
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.naverPassword)
        }
        root.addView(idInput); root.addView(pwInput)
        root.addView(hint("네이버 → 내정보 → 보안설정 → 2단계 인증을 켠 뒤, '애플리케이션 비밀번호'에서 발급한 값을 넣으세요."))
        loadButton = Button(this).apply {
            text = "저장하고 네이버 캘린더 불러오기"
            setOnClickListener { saveCredentials(); loadNaverCalendars() }
        }
        root.addView(loadButton)
        loadStatus = TextView(this).apply { textSize = 14f; setTextIsSelectable(true); visibility = View.GONE }
        root.addView(loadStatus)

        root.addView(label("2. 가져올 네이버 캘린더"))
        naverBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(naverBox)

        root.addView(label("3. 일정을 넣을 구글 캘린더"))
        targetSpinner = Spinner(this)
        root.addView(targetSpinner)
        root.addView(hint("구글 캘린더(웹)에서 '네이버 공유' 같은 캘린더를 따로 만들어 고르는 것을 추천해요. 이 앱이 만든 일정만 수정·삭제합니다."))

        syncButton = Button(this).apply {
            text = "지금 동기화"
            textSize = 18f
            setPadding(0, dp(14), 0, dp(14))
            setOnClickListener { runSync() }
        }
        root.addView(syncButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(24) })
        syncStatus = TextView(this).apply { textSize = 14f; setTextIsSelectable(true); visibility = View.GONE }
        root.addView(syncStatus)

        root.addView(Switch(this).apply {
            text = "30분마다 자동 동기화"
            textSize = 15f
            isChecked = prefs.autoSync
            setPadding(0, dp(16), 0, dp(8))
            setOnCheckedChangeListener { _, on ->
                prefs.autoSync = on
                SyncWorker.schedule(this@MainActivity, on)
                toast(if (on) "자동 동기화를 켰어요" else "자동 동기화를 껐어요")
            }
        })

        root.addView(label("기록", 14f))
        logView = TextView(this).apply {
            textSize = 13f
            setTextIsSelectable(true)
            text = prefs.lastLog.ifEmpty { "아직 실행 기록이 없어요." }
        }
        root.addView(logView)

        setContentView(ScrollView(this).apply { addView(root) })
        title = "네이버 → 구글 캘린더"

        renderNaverCalendars(prefs.naverCalendars)
        if (SyncEngine.hasCalendarPermission(this)) loadDeviceCalendars()
        else requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 1)
    }

    override fun onResume() {
        super.onResume()
        if (::logView.isInitialized && prefs.lastLog.isNotEmpty() && syncButton.isEnabled && logView.text.startsWith("[")) {
            logView.text = prefs.lastLog
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (SyncEngine.hasCalendarPermission(this)) loadDeviceCalendars()
        else toast("캘린더 권한이 있어야 구글 캘린더에 일정을 넣을 수 있어요")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun saveCredentials() {
        prefs.naverId = idInput.text.toString().trim()
        prefs.naverPassword = pwInput.text.toString().trim()
    }

    private fun loadDeviceCalendars() {
        deviceCalendars = engine.writableCalendars()
        val names = deviceCalendars.map { "${it.name}  (${it.account})" }
        targetSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        val idx = deviceCalendars.indexOfFirst { it.id == prefs.targetCalendarId }
        if (idx >= 0) targetSpinner.setSelection(idx)
        targetSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.targetCalendarId = deviceCalendars[position].id
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        if (deviceCalendars.isEmpty()) toast("쓸 수 있는 캘린더가 없어요. 폰에 구글 계정이 연결되어 있는지 확인하세요")
    }

    private fun renderNaverCalendars(cals: List<NaverCalendar>) {
        naverBox.removeAllViews()
        if (cals.isEmpty()) { naverBox.addView(hint("위에서 '네이버 캘린더 불러오기'를 눌러 주세요.")); return }
        val excluded = prefs.excludedUrls.toMutableSet()
        for (c in cals) {
            naverBox.addView(CheckBox(this).apply {
                text = c.name
                isChecked = c.url !in excluded
                setOnCheckedChangeListener { _, on ->
                    if (on) excluded.remove(c.url) else excluded.add(c.url)
                    prefs.excludedUrls = excluded.toSet()
                }
            })
        }
    }

    private fun showStatus(view: TextView, text: String, error: Boolean = false) {
        view.visibility = View.VISIBLE
        view.setTextColor(if (error) Color.rgb(200, 40, 40) else Color.rgb(30, 110, 60))
        view.text = text
    }

    private fun errorText(e: Throwable): String =
        if (e is NaverAuthException) e.message.orEmpty() else "${e.javaClass.simpleName}: ${e.message}"

    private fun loadNaverCalendars() {
        if (prefs.naverId.isBlank() || prefs.naverPassword.isBlank()) {
            showStatus(loadStatus, "아이디와 앱 비밀번호를 입력하세요", error = true); return
        }
        loadButton.isEnabled = false
        loadButton.text = "불러오는 중…"
        showStatus(loadStatus, "저장했어요. 네이버에 접속하는 중…")
        Thread {
            val result: Pair<String, Boolean> = try {
                val cals = engine.loadNaverCalendars()
                runOnUiThread { renderNaverCalendars(cals) }
                "네이버 캘린더 ${cals.size}개를 찾았어요. 아래에서 고르세요." to false
            } catch (e: Throwable) {
                "불러오기 실패\n${errorText(e)}" to true
            }
            runOnUiThread {
                showStatus(loadStatus, result.first, result.second)
                logView.text = result.first
                loadButton.isEnabled = true
                loadButton.text = "저장하고 네이버 캘린더 불러오기"
            }
        }.start()
    }

    private fun runSync() {
        saveCredentials()
        if (deviceCalendars.isNotEmpty() && targetSpinner.selectedItemPosition >= 0) {
            prefs.targetCalendarId = deviceCalendars[targetSpinner.selectedItemPosition].id
        }
        syncButton.isEnabled = false
        syncButton.text = "동기화 중…"
        showStatus(syncStatus, "동기화 중…")
        val lines = StringBuilder()
        logView.text = ""
        Thread {
            val time = SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(Date())
            val result = try {
                engine.run { line -> runOnUiThread { lines.appendLine(line); logView.text = lines } }
            } catch (e: Throwable) {
                "실패: ${errorText(e)}"
            }
            prefs.lastLog = "[$time] $result"
            runOnUiThread {
                lines.appendLine().appendLine(result)
                logView.text = lines
                renderNaverCalendars(prefs.naverCalendars)
                syncButton.isEnabled = true
                syncButton.text = "지금 동기화"
                showStatus(syncStatus, result, result.startsWith("실패"))
            }
        }.start()
    }
}
