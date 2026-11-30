package com.engguinness.naversync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        val time = SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(Date())
        return try {
            val summary = SyncEngine(applicationContext).run { }
            prefs.lastLog = "[$time 자동] $summary"
            Result.success()
        } catch (e: NaverAuthException) {
            prefs.lastLog = "[$time 자동] ${e.message}"
            Result.failure()
        } catch (e: Exception) {
            prefs.lastLog = "[$time 자동] 실패: ${e.message}"
            Result.retry()
        }
    }

    companion object {
        private const val NAME = "naver-calendar-sync"

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) { wm.cancelUniqueWork(NAME); return }
            val request = PeriodicWorkRequest.Builder(SyncWorker::class.java, 30, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
