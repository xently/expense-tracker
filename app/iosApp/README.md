# iOS Application Environment

This module contains the iOS native shell and Xcode project wrapper for the Sugarcane Expense
Tracker, presenting the shared Compose Multiplatform UI through `ComposeUIViewController`.

---

## Environment Configurations

### 1. Build & Module Configuration

- **Module Path:** `app/iosApp`
- **Product Type:** `ios/app`
- **Xcode Project:** `module.xcodeproj` (Scheme: `iosApp`)
- **Main Swift Entry Point:** `src/iosApp.swift` (`@main struct iOSApp: App`)
- **Kotlin UI Controller:** `src/ViewController.kt` exports `MainViewController()` wrapping
  `ComposeUIViewController { App() }`.

### 2. iOS Target & System Configuration (`src/Info.plist`)

- **Bundle Identifier:** `co.ke.xently.expense.tracker.iosApp`
- **Executable Name:** `$(EXECUTABLE_NAME)`
- **Device Capabilities:** `arm64` architecture requirement.
- **Orientation Support:** Portrait and Landscape modes (`UIInterfaceOrientationPortrait`,
  `UIInterfaceOrientationLandscapeLeft`, etc.).

### 3. Assets & Icons

- App icons and assets are managed via the standard asset catalog in
  `src/Assets.xcassets/AppIcon.appiconset`.

### 4. Firebase Cloud Messaging (FCM / APNs) Configuration

- For iOS push notifications, place your `GoogleService-Info.plist` file in `app/iosApp/src/`.

---

## Running the iOS App

```bash
# Launch on an iOS Simulator or connected physical device (requires macOS with Xcode)
./kotlin run -m iosApp
```

The iOS client defaults to `https://dev.api.expense.tracker.xently.co.ke`. To target a local backend
during development without modifying tracked files, set the `EXPENSE_TRACKER_API_URL` environment
variable in the Xcode run scheme (or via `SIMCTL_CHILD_EXPENSE_TRACKER_API_URL=http://127.0.0.1:8081`
for Simulator runs), or configure `EXPENSE_TRACKER_API_URL` in `Info.plist`.
