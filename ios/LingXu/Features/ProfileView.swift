import PhotosUI
import SwiftUI
import UIKit

struct ProfileView: View {
    @Environment(AppModel.self) private var model

    @State private var nicknameDraft = ""
    @State private var nicknameDirty = false
    @State private var savingNickname = false
    @State private var uploadingAvatar = false
    @State private var pickerItem: PhotosPickerItem?
    @State private var cropSource: CropSource?
    @State private var errorMessage: String?
    @State private var infoMessage: String?
    @State private var confirmSignOut = false

    private struct CropSource: Identifiable {
        let id = UUID()
        let image: UIImage
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    avatarCard
                    nicknameCard
                    accountCard
                    signOutButton
                }
                .padding(16)
            }
            .brandScreenBackground()
            .navigationTitle("我的")
            .navigationBarTitleDisplayMode(.inline)
            .scrollDismissesKeyboard(.interactively)
            .onAppear { syncDraft() }
            .onChange(of: model.profile?.nickname) { _, _ in syncDraft() }
            .onChange(of: pickerItem) { _, newItem in
                guard let newItem else { return }
                Task { @MainActor in
                    await loadPickedImage(newItem)
                }
            }
            .fullScreenCover(item: $cropSource) { source in
                AvatarCropView(
                    source: source.image,
                    onCancel: { cropSource = nil },
                    onConfirm: { data in
                        cropSource = nil
                        Task { @MainActor in
                            await uploadAvatar(data)
                        }
                    }
                )
            }
            .confirmationDialog("退出当前账号？", isPresented: $confirmSignOut, titleVisibility: .visible) {
                Button("退出登录", role: .destructive) { model.signOut() }
                Button("取消", role: .cancel) {}
            } message: {
                Text("本机已录制的音频会保留，重新登录后可继续上传。")
            }
        }
    }

    // MARK: - Avatar

    private var avatarCard: some View {
        VStack(spacing: 12) {
            ZStack {
                AvatarCircle(image: model.avatarImage, initial: model.avatarInitial, size: 88)
                if uploadingAvatar {
                    ProgressView()
                        .tint(Brand.onPrimary)
                        .frame(width: 88, height: 88)
                        .background(Color.black.opacity(0.32))
                        .clipShape(Circle())
                }
            }
            PhotosPicker(selection: $pickerItem, matching: .images) {
                Text("更换头像")
                    .font(.subheadline.weight(.semibold))
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(.bordered)
            .tint(Brand.primary)
            .disabled(uploadingAvatar)

            Text("选择本地图片后可拖动、缩放裁切，保存后会自动同步到今日页右上角。")
                .font(.footnote)
                .foregroundStyle(Brand.onSurfaceVariant)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity)
        .brandCard()
    }

    // MARK: - Nickname

    private var nicknameCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("昵称")
                .font(.headline)
                .foregroundStyle(Brand.onSurface)
            HStack(spacing: 8) {
                TextField("昵称", text: $nicknameDraft)
                    .brandInput()
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .onChange(of: nicknameDraft) { _, newValue in
                        if newValue.count > 32 {
                            nicknameDraft = String(newValue.prefix(32))
                            return
                        }
                        nicknameDirty = newValue != (model.profile?.nickname ?? "")
                    }
                Button("保存") { saveNickname() }
                    .buttonStyle(.borderedProminent)
                    .tint(Brand.primary)
                    .disabled(savingNickname || !nicknameDirty || nicknameDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            Text("最多 32 个字符，保存后会同步到今日页问候语。")
                .font(.footnote)
                .foregroundStyle(Brand.onSurfaceVariant)
        }
        .brandCard()
    }

    // MARK: - Account info

    private var accountCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("账号与设备")
                .font(.headline)
                .foregroundStyle(Brand.onSurface)
            infoRow("邮箱", emailText)
            infoRow("设备", model.session.deviceName.isEmpty ? "iPhone" : model.session.deviceName)
            infoRow("服务", APIClient.normalizeServerUrl(model.session.serverUrl))
            infoRow("版本", Self.versionText)
            if let infoMessage {
                Text(infoMessage)
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Brand.primary)
            }
            if let errorMessage {
                ErrorBanner(message: errorMessage)
            }
        }
        .brandCard()
    }

    private var emailText: String {
        let email = model.profile?.email?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return email.isEmpty ? "—" : email
    }

    private func infoRow(_ label: String, _ value: String) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Text(label)
                .font(.footnote)
                .foregroundStyle(Brand.onSurfaceVariant)
                .frame(width: 40, alignment: .leading)
            Text(value)
                .font(.footnote)
                .foregroundStyle(Brand.onSurface)
                .frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var signOutButton: some View {
        Button {
            confirmSignOut = true
        } label: {
            Text("退出登录")
                .font(.subheadline.weight(.semibold))
                .frame(maxWidth: .infinity, minHeight: 46)
        }
        .buttonStyle(.bordered)
        .tint(Brand.error)
    }

    private static var versionText: String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "0.1.0"
        let build = info?["CFBundleVersion"] as? String ?? "1"
        return "\(short) (\(build))"
    }

    // MARK: - Actions

    private func syncDraft() {
        guard !nicknameDirty else { return }
        nicknameDraft = model.profile?.nickname ?? ""
    }

    @MainActor
    private func loadPickedImage(_ item: PhotosPickerItem) async {
        defer { pickerItem = nil }
        do {
            guard let data = try await item.loadTransferable(type: Data.self),
                  let raw = UIImage(data: data)
            else {
                errorMessage = "无法读取所选图片，请换一张"
                return
            }
            let prepared = raw.downscaled(maxDimension: 2048).normalizedUp()
            errorMessage = nil
            infoMessage = nil
            cropSource = CropSource(image: prepared)
        } catch {
            errorMessage = "无法读取所选图片，请换一张"
        }
    }

    @MainActor
    private func uploadAvatar(_ data: Data) async {
        uploadingAvatar = true
        errorMessage = nil
        infoMessage = nil
        defer { uploadingAvatar = false }
        do {
            try await model.uploadAvatar(data)
            infoMessage = "头像已更新"
        } catch {
            errorMessage = error.friendlyMessage
        }
    }

    @MainActor
    private func saveNickname() {
        let clean = nicknameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else {
            errorMessage = "请填写昵称"
            return
        }
        savingNickname = true
        errorMessage = nil
        infoMessage = nil
        Task { @MainActor in
            defer { savingNickname = false }
            do {
                try await model.saveNickname(clean)
                nicknameDirty = false
                infoMessage = "昵称已保存"
            } catch {
                errorMessage = error.friendlyMessage
            }
        }
    }
}
