package co.ke.xently.expense.tracker.di

import org.koin.core.context.startKoin
import org.koin.core.module.Module
import org.koin.dsl.KoinAppDeclaration

internal actual fun startPlatformKoin(workspaceModule: Module, appDeclaration: KoinAppDeclaration) {
    startKoin {
        appDeclaration()
        modules(workspaceModule)
    }
}
