package co.ke.xently.expense.tracker

import android.app.Application
import co.ke.xently.expense.tracker.auth.initializeAndroidOAuth
import co.ke.xently.expense.tracker.data.initializeClientStorage
import co.ke.xently.expense.tracker.di.initKoin

class ExpenseTrackerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        initializeClientStorage(applicationContext)
        initializeAndroidOAuth(this)
        initKoin()
    }
}
