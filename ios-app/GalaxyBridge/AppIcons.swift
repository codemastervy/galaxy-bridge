import Foundation
import SwiftUI
import UIKit
import WearLink

/// Looks up iPhone app icons for the watch's notifications. The watch asks once per app
/// ("iconReq"); this finds the app on the App Store (iTunes Lookup API), shrinks the artwork to a
/// small PNG and sends it back ("appIcon"). Apple's own apps aren't on the store, so they get a
/// drawn SF Symbol instead. Icons are cached here too, for the notification filter list.
@MainActor
final class AppIconService: ObservableObject {
    static let shared = AppIconService()

    @Published private(set) var icons: [String: UIImage] = [:]
    private var inFlight: Set<String> = []
    private let dir: URL = {
        let d = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("AppIcons")
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }()

    /// Symbols for Apple apps that send notifications but aren't on the App Store.
    static let appleSymbols: [String: (String, UIColor)] = [
        "com.apple.MobileSMS": ("message.fill", .systemGreen),
        "com.apple.mobilephone": ("phone.fill", .systemGreen),
        "com.apple.facetime": ("video.fill", .systemGreen),
        "com.apple.mobilemail": ("envelope.fill", .systemBlue),
        "com.apple.mobilecal": ("calendar", .systemRed),
        "com.apple.reminders": ("checklist", .systemOrange),
        "com.apple.Health": ("heart.fill", .systemPink),
        "com.apple.findmy": ("location.fill", .systemGreen),
        "com.apple.mobiletimer": ("alarm.fill", .systemOrange),
        "com.apple.Passbook": ("wallet.pass.fill", .black),
        "com.apple.news": ("newspaper.fill", .systemRed),
        "com.apple.weather": ("cloud.sun.fill", .systemBlue),
        "com.apple.Fitness": ("figure.run", .systemGreen),
        "com.apple.Home": ("house.fill", .systemOrange),
        "com.apple.AppStore": ("bag.fill", .systemBlue),
        "com.apple.Preferences": ("gearshape.fill", .systemGray),
        "com.apple.mobileslideshow": ("photo.fill", .systemYellow),
        "com.apple.Music": ("music.note", .systemPink),
        "com.apple.podcasts": ("mic.fill", .systemPurple),
        "com.apple.shortcuts": ("square.stack.3d.up.fill", .systemIndigo),
        "com.apple.mobilenotes": ("note.text", .systemYellow),
        "com.apple.VoiceMemos": ("waveform", .systemRed),
    ]

    func icon(for app: String) -> UIImage? {
        if let i = icons[app] { return i }
        guard AppIconProtocol.isBundleId(app),
              let data = try? Data(contentsOf: file(app)), let img = UIImage(data: data) else { return nil }
        icons[app] = img
        return img
    }

    /// Answers the watch's "iconReq".
    func handleRequest(_ body: [String: Any], reply: @escaping ([String: Any]) -> Void) {
        guard let app = AppIconProtocol.request(body), !inFlight.contains(app) else { return }
        if let cached = try? Data(contentsOf: file(app)) {
            reply(AppIconProtocol.reply(app: app, png: cached))
            return
        }
        inFlight.insert(app)
        Task {
            let png = await self.fetch(app)
            self.inFlight.remove(app)
            if let png {
                try? png.write(to: self.file(app))
                self.icons[app] = UIImage(data: png)
            }
            reply(AppIconProtocol.reply(app: app, png: png))
        }
    }

    /// Fills the filter list's icons from cache or the App Store, without involving the watch.
    func prefetch(_ apps: [String]) {
        for app in apps.prefix(60) where icon(for: app) == nil && !inFlight.contains(app) && AppIconProtocol.isBundleId(app) {
            inFlight.insert(app)
            Task {
                let png = await self.fetch(app)
                self.inFlight.remove(app)
                if let png { try? png.write(to: self.file(app)); self.icons[app] = UIImage(data: png) }
            }
        }
    }

    private func file(_ app: String) -> URL { dir.appendingPathComponent(app + ".png") }

    private func fetch(_ app: String) async -> Data? {
        if let (symbol, color) = Self.appleSymbols[app] { return Self.drawSymbol(symbol, color) }
        // The App Store storefront for the user's region finds region-only apps too.
        let country = (Locale.current.region?.identifier ?? "US").lowercased()
        var c = URLComponents(string: "https://itunes.apple.com/lookup")!
        c.queryItems = [URLQueryItem(name: "bundleId", value: app), URLQueryItem(name: "country", value: country)]
        guard let url = c.url,
              let (data, _) = try? await URLSession.shared.data(from: url),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let result = (json["results"] as? [[String: Any]])?.first,
              let art = (result["artworkUrl100"] as? String ?? result["artworkUrl60"] as? String).flatMap(URL.init(string:)),
              art.scheme == "https",
              let (imageData, _) = try? await URLSession.shared.data(from: art),
              let image = UIImage(data: imageData) else { return nil }
        return Self.shrink(image)
    }

    /// A rounded square at the size the watch shows, as PNG.
    static func shrink(_ image: UIImage) -> Data? {
        let size = CGSize(width: AppIconProtocol.sizePx, height: AppIconProtocol.sizePx)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let png = UIGraphicsImageRenderer(size: size, format: format).pngData { _ in
            UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: size.width * 0.225).addClip()
            image.draw(in: CGRect(origin: .zero, size: size))
        }
        return png.count <= AppIconProtocol.maxPNGBytes ? png : nil
    }

    static func drawSymbol(_ name: String, _ color: UIColor) -> Data? {
        let size = CGSize(width: AppIconProtocol.sizePx, height: AppIconProtocol.sizePx)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let config = UIImage.SymbolConfiguration(pointSize: size.width * 0.5, weight: .semibold)
        guard let symbol = UIImage(systemName: name, withConfiguration: config)?
            .withTintColor(.white, renderingMode: .alwaysOriginal) else { return nil }
        return UIGraphicsImageRenderer(size: size, format: format).pngData { _ in
            let rect = CGRect(origin: .zero, size: size)
            color.setFill()
            UIBezierPath(roundedRect: rect, cornerRadius: size.width * 0.225).fill()
            let s = symbol.size
            symbol.draw(in: CGRect(x: (size.width - s.width) / 2, y: (size.height - s.height) / 2, width: s.width, height: s.height))
        }
    }
}

/// An app's icon in a list row, or a neutral placeholder until it has loaded.
struct AppIconView: View {
    let app: String
    @ObservedObject private var service = AppIconService.shared

    var body: some View {
        Group {
            if let img = service.icon(for: app) {
                Image(uiImage: img).resizable()
            } else {
                RoundedRectangle(cornerRadius: 6).fill(.quaternary)
                    .overlay(Image(systemName: "app.fill").foregroundStyle(.secondary).font(.caption))
            }
        }
        .frame(width: 28, height: 28)
        .clipShape(RoundedRectangle(cornerRadius: 6.5, style: .continuous))
    }
}
