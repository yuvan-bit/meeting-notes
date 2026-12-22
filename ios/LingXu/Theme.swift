import SwiftUI
import UIKit

/// Brand palette mirrored from the Android "paper & ink" theme so both apps look like one product.
enum Brand {
    static let primary = Color(hex: 0x163C35)
    static let onPrimary = Color(hex: 0xFFFCF6)
    static let primaryContainer = Color(hex: 0xDCE8DD)
    static let onPrimaryContainer = Color(hex: 0x12342D)
    static let secondary = Color(hex: 0x83543D)
    static let secondaryContainer = Color(hex: 0xF1E1D6)
    static let background = Color(hex: 0xF6F2E8)
    static let surface = Color(hex: 0xFFFDF8)
    static let surfaceVariant = Color(hex: 0xE9E5DC)
    static let onSurface = Color(hex: 0x202923)
    static let onSurfaceVariant = Color(hex: 0x4F5A53)
    static let outlineVariant = Color(hex: 0xD8D3C8)
    static let error = Color(hex: 0xB3261E)
    static let errorContainer = Color(hex: 0xF7DEDA)
    static let onErrorContainer = Color(hex: 0x601410)
}

extension Color {
    init(hex: UInt32) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255.0,
            green: Double((hex >> 8) & 0xFF) / 255.0,
            blue: Double(hex & 0xFF) / 255.0,
            opacity: 1.0
        )
    }
}

extension View {
    /// Paper-style card used across the app.
    func brandCard(padding: CGFloat = 16) -> some View {
        self
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Brand.surface)
            .overlay(
                RoundedRectangle(cornerRadius: 20, style: .continuous)
                    .stroke(Brand.outlineVariant, lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
    }

    /// Rounded text input surface.
    func brandInput() -> some View {
        self
            .textFieldStyle(.plain)
            .padding(.horizontal, 12)
            .padding(.vertical, 11)
            .background(Brand.surface)
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(Brand.outlineVariant, lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    func brandScreenBackground() -> some View {
        self.background(Brand.background.ignoresSafeArea())
    }
}

struct AvatarCircle: View {
    let image: UIImage?
    let initial: String
    var size: CGFloat = 46

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
            } else {
                Text(initial)
                    .font(.system(size: size * 0.42, weight: .bold, design: .serif))
                    .foregroundStyle(Brand.primary)
            }
        }
        .frame(width: size, height: size)
        .background(Brand.surface)
        .clipShape(Circle())
        .overlay(Circle().stroke(Brand.outlineVariant, lineWidth: 1))
    }
}

struct BrandMark: View {
    var size: CGFloat = 64

    var body: some View {
        ZStack {
            Circle().fill(Brand.primary)
            Text("聆")
                .font(.system(size: size * 0.46, weight: .bold, design: .serif))
                .foregroundStyle(Brand.onPrimary)
        }
        .frame(width: size, height: size)
    }
}

struct ErrorBanner: View {
    let message: String

    var body: some View {
        Text(message)
            .font(.footnote)
            .foregroundStyle(Brand.onErrorContainer)
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Brand.errorContainer)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}

struct StatusPill: View {
    let text: String
    var tint: Color = Brand.primary

    var body: some View {
        Text(text)
            .font(.caption2.weight(.medium))
            .foregroundStyle(tint)
            .padding(.horizontal, 9)
            .padding(.vertical, 4)
            .background(tint.opacity(0.10))
            .clipShape(Capsule())
    }
}

extension Error {
    /// User-facing text without leaking raw network stack details.
    var friendlyMessage: String {
        if let error = self as? APIError, let text = error.errorDescription, !text.isEmpty {
            return text
        }
        if let localized = self as? LocalizedError, let text = localized.errorDescription, !text.isEmpty {
            return text
        }
        return "操作失败，请稍后重试"
    }
}
