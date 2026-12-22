import SwiftUI
import UIKit

/// Drag, pinch and slider zoom free-crop for a square avatar. Geometry mirrors
/// the Android implementation: the image is aspect-filled into a square canvas,
/// zoomed 1x–5x, and the visible square is mapped back to source pixels.
struct AvatarCropView: View {
    private let image: UIImage
    private let onCancel: () -> Void
    private let onConfirm: (Data) -> Void

    @State private var zoom: CGFloat = 1
    @State private var lastZoom: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var lastOffset: CGSize = .zero
    @State private var canvasSide: CGFloat = 1

    init(source: UIImage, onCancel: @escaping () -> Void, onConfirm: @escaping (Data) -> Void) {
        image = source.normalizedUp()
        self.onCancel = onCancel
        self.onConfirm = onConfirm
    }

    var body: some View {
        VStack(spacing: 14) {
            HStack {
                Button("取消") { onCancel() }
                    .foregroundStyle(Brand.onSurfaceVariant)
                Spacer()
                Text("裁切头像")
                    .font(.headline)
                    .foregroundStyle(Brand.onSurface)
                Spacer()
                Button("完成") { confirm() }
                    .font(.headline)
                    .foregroundStyle(Brand.primary)
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)

            Text("拖动图片调整位置，双指捏合或拖动滑杆缩放")
                .font(.footnote)
                .foregroundStyle(Brand.onSurfaceVariant)

            GeometryReader { geo in
                let side = max(1, min(geo.size.width, geo.size.height) - 28)
                ZStack {
                    Color.black.opacity(0.92)
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFill()
                        .frame(width: side, height: side)
                        .scaleEffect(zoom)
                        .offset(offset)
                    Circle()
                        .strokeBorder(Color.white.opacity(0.95), lineWidth: 2)
                        .frame(width: side - 10, height: side - 10)
                        .allowsHitTesting(false)
                }
                .frame(width: side, height: side)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .contentShape(Rectangle())
                .gesture(dragGesture(side: side))
                .simultaneousGesture(zoomGesture(side: side))
                .position(x: geo.size.width / 2, y: geo.size.height / 2)
                .onAppear { canvasSide = side }
                .onChange(of: side) { _, newValue in
                    canvasSide = newValue
                    offset = clamped(offset, side: newValue, zoom: zoom)
                    lastOffset = offset
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            VStack(spacing: 10) {
                HStack(spacing: 12) {
                    Image(systemName: "minus.magnifyingglass")
                        .foregroundStyle(Brand.onSurfaceVariant)
                    Slider(
                        value: Binding(
                            get: { zoom },
                            set: { newValue in
                                zoom = min(max(newValue, 1), 5)
                                lastZoom = zoom
                                offset = clamped(offset, side: canvasSide, zoom: zoom)
                                lastOffset = offset
                            }
                        ),
                        in: 1...5
                    )
                    .tint(Brand.primary)
                    Image(systemName: "plus.magnifyingglass")
                        .foregroundStyle(Brand.onSurfaceVariant)
                }
                Button("重置") {
                    zoom = 1
                    lastZoom = 1
                    offset = .zero
                    lastOffset = .zero
                }
                .font(.footnote.weight(.medium))
                .foregroundStyle(Brand.primary)
            }
            .padding(.horizontal, 24)
            .padding(.bottom, 20)
        }
        .background(Brand.background.ignoresSafeArea())
    }

    // MARK: - Gestures

    private func dragGesture(side: CGFloat) -> some Gesture {
        DragGesture()
            .onChanged { value in
                let proposed = CGSize(
                    width: lastOffset.width + value.translation.width,
                    height: lastOffset.height + value.translation.height
                )
                offset = clamped(proposed, side: side, zoom: zoom)
            }
            .onEnded { _ in
                lastOffset = offset
            }
    }

    private func zoomGesture(side: CGFloat) -> some Gesture {
        MagnificationGesture()
            .onChanged { value in
                zoom = min(max(lastZoom * value, 1), 5)
                offset = clamped(offset, side: side, zoom: zoom)
            }
            .onEnded { _ in
                lastZoom = zoom
                lastOffset = offset
            }
    }

    private func clamped(_ value: CGSize, side: CGFloat, zoom z: CGFloat) -> CGSize {
        let size = image.size
        guard size.width > 1, size.height > 1, side > 1 else { return .zero }
        let base = side / min(size.width, size.height)
        let maxX = max(0, (size.width * base * z - side) / 2)
        let maxY = max(0, (size.height * base * z - side) / 2)
        return CGSize(
            width: min(max(value.width, -maxX), maxX),
            height: min(max(value.height, -maxY), maxY)
        )
    }

    // MARK: - Crop

    private func confirm() {
        let side = max(canvasSide, 1)
        let z = min(max(zoom, 1), 5)
        let size = image.size
        guard size.width > 1, size.height > 1 else {
            onCancel()
            return
        }
        let base = side / min(size.width, size.height)
        let cropSide = side / (base * z)
        let centerX = size.width / 2 - offset.width / (base * z)
        let centerY = size.height / 2 - offset.height / (base * z)
        let bounds = CGRect(origin: .zero, size: size)
        let rect = CGRect(
            x: centerX - cropSide / 2,
            y: centerY - cropSide / 2,
            width: cropSide,
            height: cropSide
        ).intersection(bounds)
        let pixelRect = rect.integral.intersection(bounds)
        guard pixelRect.width > 1, pixelRect.height > 1,
              let cropped = image.cgImage?.cropping(to: pixelRect)
        else {
            onCancel()
            return
        }

        let outputSide: CGFloat = 512
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        format.opaque = true
        let rendered = UIGraphicsImageRenderer(
            size: CGSize(width: outputSide, height: outputSide),
            format: format
        ).image { _ in
            UIImage(cgImage: cropped).draw(in: CGRect(x: 0, y: 0, width: outputSide, height: outputSide))
        }
        guard let data = rendered.jpegData(compressionQuality: 0.9) else {
            onCancel()
            return
        }
        onConfirm(data)
    }
}
