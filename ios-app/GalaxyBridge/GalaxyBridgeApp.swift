import AVKit
import SwiftUI

/// The app's long-lived parts, wired together once at launch. iOS starts the app in the background
/// for the watch (Bluetooth), Siri or Control Centre without showing a window, so none of this can
/// wait for a view: health data would stay unanswered and an SOS alert unseen.
@MainActor
final class AppModel {
    static let shared = AppModel()

    let link = WatchLink.shared
    let health = HealthSync()
    let camera = Camera()
    let phone = PhoneServices()
    let hub = FeatureHub()
    let extras = MediaProductivityHub()

    private init() {
        hub.send = { [link] message in link.send(message) }
        hub.isConnected = { [link] in link.status == .connected }
        hub.awaitRoom = { [link] in await link.awaitRoom() }
        hub.health = health
        hub.camera = camera
        link.onFeature = { [hub] type, body in hub.handle(type, body) }
        camera.onFrame = { [hub] jpeg in hub.sendFrame(jpeg) }
        camera.onStateChange = { [hub, camera] in camera.updateStreaming(); hub.sendCameraState() }
        link.onSamples = { [health] id, items in await health.save(batchId: id, items) }
        link.onShutter = { [camera] in camera.capture() }
        link.onFindPhone = { [phone] on in phone.findPhone(on) }
        link.onConnected = { [phone, hub] in phone.refresh(); hub.onConnected() }
        phone.send = { [link] message in link.send(message) }
        extras.install(link: link, health: health)
        CallsSafetyStore.shared.stopFindingPhone = { [phone] in phone.findPhone(false) }
        // Also sets the notification delegate, in time for the tap that started the app.
        CallsSafetyStore.shared.attach(hub)
    }
}

@main
struct GalaxyBridgeApp: App {
    @StateObject private var link: WatchLink
    @StateObject private var health: HealthSync
    @StateObject private var camera: Camera
    @StateObject private var phone: PhoneServices
    @StateObject private var hub: FeatureHub
    @StateObject private var extras: MediaProductivityHub

    init() {
        // Siri, Shortcuts and Control Centre may start the app in the background; hook them up first.
        WatchIntentBridge.install()
        let m = AppModel.shared
        _link = StateObject(wrappedValue: m.link)
        _health = StateObject(wrappedValue: m.health)
        _camera = StateObject(wrappedValue: m.camera)
        _phone = StateObject(wrappedValue: m.phone)
        _hub = StateObject(wrappedValue: m.hub)
        _extras = StateObject(wrappedValue: m.extras)
    }

    var body: some Scene {
        WindowGroup {
            Dashboard()
                .environmentObject(link)
                .environmentObject(health)
                .environmentObject(camera)
                .environmentObject(phone)
                .environmentObject(hub)
                .environmentObject(extras)
        }
    }
}

struct CameraScreen: View {
    @EnvironmentObject var camera: Camera
    @Environment(\.dismiss) private var dismiss
    @State private var flash = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            CameraPreview(session: camera.session, onHardwareShutter: shoot)
                .ignoresSafeArea()
            Color.white.opacity(flash ? 0.8 : 0).ignoresSafeArea().allowsHitTesting(false)

            VStack {
                HStack {
                    Button { dismiss() } label: {
                        Image(systemName: "xmark")
                            .font(.headline)
                            .frame(width: 44, height: 44)
                            .background(.ultraThinMaterial, in: Circle())
                    }
                    .accessibilityLabel("Close camera")
                    Spacer()
                    Label("Watch shutter ready", systemImage: "applewatch.radiowaves.left.and.right")
                        .font(.caption.weight(.semibold))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .background(.ultraThinMaterial, in: Capsule())
                }
                .foregroundStyle(.white)
                .padding(.horizontal)

                Spacer()

                if let message = camera.message {
                    Text(message)
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(.ultraThinMaterial, in: Capsule())
                        .transition(.opacity)
                }

                Button(action: shoot) {
                    ZStack {
                        Circle().stroke(.white, lineWidth: 5).frame(width: 80, height: 80)
                        Circle().fill(.white).frame(width: 66, height: 66)
                    }
                }
                .accessibilityLabel("Take photo")
                .padding(.vertical, 24)
            }
        }
        .task { await camera.start() }
        .onDisappear { camera.stop() }
        .onChange(of: camera.captureCount) { _, _ in
            withAnimation(.easeOut(duration: 0.05)) { flash = true }
            withAnimation(.easeIn(duration: 0.25).delay(0.05)) { flash = false }
        }
    }

    private func shoot() { camera.capture() }
}
