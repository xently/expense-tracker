package co.ke.xently.expense.tracker.di

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import co.ke.xently.expense.tracker.auth.OAuthClient
import co.ke.xently.expense.tracker.auth.createOAuthClient
import co.ke.xently.expense.tracker.data.AuthTokenStore
import co.ke.xently.expense.tracker.data.KtorProjectApi
import co.ke.xently.expense.tracker.data.ProjectApi
import co.ke.xently.expense.tracker.data.SelectedProjectStore
import co.ke.xently.expense.tracker.data.ThemePreferenceStore
import co.ke.xently.expense.tracker.data.WorkspaceCache
import co.ke.xently.expense.tracker.data.createAuthTokenStore
import co.ke.xently.expense.tracker.data.createSelectedProjectStore
import co.ke.xently.expense.tracker.data.createThemePreferenceStore
import co.ke.xently.expense.tracker.data.createWorkspaceCache
import co.ke.xently.expense.tracker.viewmodel.ProjectWorkspaceViewModel
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.module.Module
import org.koin.dsl.KoinAppDeclaration
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import kotlin.reflect.KClass

internal expect fun startPlatformKoin(workspaceModule: Module, appDeclaration: KoinAppDeclaration)

private val workspaceModule = module {
    single<AuthTokenStore> { createAuthTokenStore() }
    single<OAuthClient> { createOAuthClient(tokenStore = get()) }
    single<ProjectApi> {
        val oauthClient = get<OAuthClient>()
        KtorProjectApi(
            tokenStore = get(),
            refreshAccessToken = { oauthClient.getFreshAccessToken() }
        )
    }
    single<WorkspaceCache> { createWorkspaceCache() }
    single<ThemePreferenceStore> { createThemePreferenceStore() }
    single<SelectedProjectStore> { createSelectedProjectStore() }
    factory { ProjectWorkspaceViewModel(get(), get(), get(), get(), get(), get()) }
}

fun initKoin(appDeclaration: KoinAppDeclaration = {}) {
    if (KoinPlatformTools.defaultContext().getOrNull() != null) return
    startPlatformKoin(workspaceModule, appDeclaration)
}

internal object WorkspaceDi : KoinComponent {
    fun viewModelFactory(): ViewModelProvider.Factory {
        initKoin()
        return object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(
                modelClass: KClass<T>,
                extras: CreationExtras
            ): T {
                require(modelClass == ProjectWorkspaceViewModel::class) {
                    "Unsupported ViewModel type: ${modelClass.simpleName}"
                }
                @Suppress("UNCHECKED_CAST")
                return get<ProjectWorkspaceViewModel>() as T
            }
        }
    }
}
