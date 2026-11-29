import AppAuth
import SwiftUI
import UIKit
import KotlinModules

final class SwiftAppAuthProvider: NSObject, IosOAuthProvider {
    private static let authStateKey = "xently_appauth_ios_state"
    private var currentAuthorizationFlow: OIDExternalUserAgentSession?
    private var authState: OIDAuthState?

    override init() {
        super.init()
        if let data = UserDefaults.standard.data(forKey: Self.authStateKey),
           let restored = try? NSKeyedUnarchiver.unarchivedObject(ofClass: OIDAuthState.self, from: data) {
            self.authState = restored
        }
    }

    private func saveAuthState(_ state: OIDAuthState?) {
        self.authState = state
        if let state,
           let data = try? NSKeyedArchiver.archivedData(withRootObject: state, requiringSecureCoding: true) {
            UserDefaults.standard.set(data, forKey: Self.authStateKey)
        } else {
            UserDefaults.standard.removeObject(forKey: Self.authStateKey)
        }
    }

    func resumeFlow(with url: URL) -> Bool {
        if let flow = currentAuthorizationFlow, flow.resumeExternalUserAgentFlow(with: url) {
            currentAuthorizationFlow = nil
            return true
        }
        return false
    }

    func restoreSession(callback: @escaping (String?, String?, String?) -> Void) {
        guard let state = authState, state.isAuthorized else {
            callback(nil, nil, nil)
            return
        }
        state.performAction { [weak self] accessToken, _, error in
            self?.saveAuthState(state)
            callback(accessToken, state.lastTokenResponse?.refreshToken, error?.localizedDescription)
        }
    }

    func signIn(
        issuer: String,
        clientId: String,
        redirectUri: String,
        scopes: [String],
        callback: @escaping (String?, String?, String?) -> Void
    ) {
        guard let issuerURL = URL(string: issuer),
              let redirectURL = URL(string: redirectUri) else {
            callback(nil, nil, "Invalid OAuth2 issuer or redirect URI")
            return
        }
        OIDAuthorizationService.discoverConfiguration(forIssuer: issuerURL) { [weak self] configuration, error in
            guard let self, let configuration else {
                callback(nil, nil, error?.localizedDescription ?? "Failed to discover OIDC configuration")
                return
            }
            let request = OIDAuthorizationRequest(
                configuration: configuration,
                clientId: clientId,
                clientSecret: nil,
                scopes: scopes,
                redirectURL: redirectURL,
                responseType: OIDResponseTypeCode,
                additionalParameters: nil
            )
            DispatchQueue.main.async {
                guard let rootVC = UIApplication.shared.connectedScenes
                    .compactMap({ $0 as? UIWindowScene })
                    .flatMap({ $0.windows })
                    .first(where: { $0.isKeyWindow })?.rootViewController else {
                    callback(nil, nil, "No root view controller available")
                    return
                }
                self.currentAuthorizationFlow = OIDAuthState.authState(
                    byPresenting: request,
                    presenting: rootVC
                ) { authState, authError in
                    self.currentAuthorizationFlow = nil
                    if let authState {
                        self.saveAuthState(authState)
                        callback(
                            authState.lastTokenResponse?.accessToken,
                            authState.lastTokenResponse?.refreshToken,
                            nil
                        )
                    } else {
                        callback(nil, nil, authError?.localizedDescription ?? "Authorization failed")
                    }
                }
            }
        }
    }

    func getFreshAccessToken(callback: @escaping (String?, String?, String?) -> Void) {
        guard let state = authState, state.isAuthorized else {
            callback(nil, nil, nil)
            return
        }
        state.setNeedsTokenRefresh()
        state.performAction { [weak self] accessToken, _, error in
            self?.saveAuthState(state)
            callback(accessToken, state.lastTokenResponse?.refreshToken, error?.localizedDescription)
        }
    }

    func signOut(callback: @escaping () -> Void) {
        let idToken = authState?.lastTokenResponse?.idToken
        let config = authState?.lastAuthorizationResponse.request.configuration
        saveAuthState(nil)
        guard let config,
              config.endSessionEndpoint != nil,
              let redirectURL = URL(string: "co.ke.xently.expense.tracker://oauth2redirect") else {
            callback()
            return
        }
        let request = OIDEndSessionRequest(
            configuration: config,
            idTokenHint: idToken ?? "",
            postLogoutRedirectURL: redirectURL,
            additionalParameters: nil
        )
        DispatchQueue.main.async {
            guard let rootVC = UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene })
                .flatMap({ $0.windows })
                .first(where: { $0.isKeyWindow })?.rootViewController,
                  let externalUserAgent = OIDExternalUserAgentIOS(presenting: rootVC) else {
                callback()
                return
            }
            self.currentAuthorizationFlow = OIDAuthorizationService.present(
                request,
                externalUserAgent: externalUserAgent
            ) { _, _ in
                self.currentAuthorizationFlow = nil
                callback()
            }
        }
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> some UIViewController {
        ViewControllerKt.ViewController()
    }
    func updateUIViewController(_ uiViewController: UIViewControllerType, context: Context) {}
}

struct ContentView: View {
    var body: some View {
        ComposeView().ignoresSafeArea()
    }
}

@main
struct iosApp: App {
    private let appAuthProvider = SwiftAppAuthProvider()

    init() {
        OAuthClient_iosKt.registerIosOAuthProvider(provider: appAuthProvider)
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .onOpenURL { url in
                    _ = appAuthProvider.resumeFlow(with: url)
                }
        }
    }
}
