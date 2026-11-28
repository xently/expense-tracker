package co.ke.xently.expense.tracker

import androidx.compose.ui.window.ComposeUIViewController
import co.ke.xently.expense.tracker.data.initializeClientStorage
import co.ke.xently.expense.tracker.di.initKoin

fun ViewController() = run {
    initializeClientStorage()
    initKoin()
    ComposeUIViewController { App() }
}
