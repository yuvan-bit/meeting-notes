import SwiftUI
import UIKit

struct LoginView: View {
    @Environment(AppModel.self) private var model

    @State private var registering = false
    @State private var serverUrl = APIClient.defaultServerUrl
    @State private var deviceName = ""
    @State private var email = ""
    @State private var inviteCode = ""
    @State private var nickname = ""
    @State private var verificationCode = ""
    @State private var password = ""
    @State private var confirmPassword = ""
    @State private var showPassword = false
    @State private var error: String?
    @State private var progress: String?
    @State private var busy = false
    @State private var sendingCode = false
    @State private var cooldown = 0
    @State private var cooldownToken = UUID()
    @State private var verificationSentFor: String?
    @State private var verificationNotice: String?

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                Spacer().frame(height: 24)
                BrandMark(size: 84)
                Text("聆序")
                    .font(.system(size: 30, weight: .bold, design: .serif))
                    .foregroundStyle(Brand.onSurface)
                    .padding(.top, 14)
                Text("记录，让日常有序。")
                    .font(.subheadline)
                    .foregroundStyle(Brand.onSurfaceVariant)
                    .padding(.top, 4)
                formCard.padding(.top, 22)
                footer.padding(.top, 16)
            }
            .padding(.horizontal, 20)
            .padding(.bottom, 28)
        }
        .brandScreenBackground()
        .scrollDismissesKeyboard(.interactively)
        .onAppear {
            let stored = model.session.deviceName.trimmingCharacters(in: .whitespacesAndNewlines)
            if !stored.isEmpty {
                deviceName = stored
            } else if deviceName.isEmpty {
                deviceName = String(UIDevice.current.name.prefix(40))
            }
        }
    }

    // MARK: - Layout

    private var formCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("连接聆序")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Brand.onSurface)
            Text("使用邮箱和密码登录，或填写管理员提供的邀请码注册。新账号必须持有效邀请码创建。")
                .font(.footnote)
                .foregroundStyle(Brand.onSurfaceVariant)

            modePicker

            if registering { nicknameField }
            if registering { inviteField }
            emailField
            if registering {
                sendCodeButton
                verificationCodeField
            }
            passwordField
            if registering { confirmPasswordField }

            #if DEBUG
            debugSection
            #endif

            if let error {
                ErrorBanner(message: error)
            } else if let notice = model.notice {
                ErrorBanner(message: notice)
            }

            submitButton

            Text(progress ?? "一台手机绑定一个账号。密码仅用于本次登录，不会保存在手机上。")
                .font(.footnote)
                .foregroundStyle(Brand.onSurfaceVariant)
        }
        .brandCard(padding: 18)
    }

    private var modePicker: some View {
        HStack(spacing: 6) {
            modeButton("登录", selected: !registering) { switchMode(false) }
            modeButton("邀请注册", selected: registering) { switchMode(true) }
        }
    }

    private func modeButton(_ label: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(selected ? Brand.onPrimaryContainer : Brand.onSurfaceVariant)
                .frame(maxWidth: .infinity, minHeight: 44)
                .background(selected ? Brand.primaryContainer : Brand.surfaceVariant)
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(busy || sendingCode)
    }

    private var nicknameField: some View {
        labeledField("昵称（最多 32 个字符，无需真实姓名）") {
            TextField("你希望显示的名字", text: $nickname)
                .textContentType(.nickname)
                .brandInput()
                .disabled(busy || sendingCode)
                .onChange(of: nickname) { _, newValue in
                    if newValue.count > 32 { nickname = String(newValue.prefix(32)) }
                    error = nil
                }
        }
    }

    private var inviteField: some View {
        labeledField("邀请码") {
            TextField("请输入管理员提供的邀请码", text: $inviteCode)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .brandInput()
                .disabled(busy || sendingCode)
                .onChange(of: inviteCode) { _, newValue in
                    let clipped = String(newValue.prefix(128))
                    if clipped != newValue { inviteCode = clipped; return }
                    invalidateVerification()
                    error = nil
                }
        }
    }

    private var emailField: some View {
        labeledField("邮箱") {
            TextField("name@example.com", text: $email)
                .keyboardType(.emailAddress)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textContentType(.username)
                .brandInput()
                .disabled(busy || sendingCode)
                .onChange(of: email) { _, newValue in
                    let clipped = String(newValue.prefix(254))
                    if clipped != newValue { email = clipped; return }
                    invalidateVerification()
                    error = nil
                }
        }
    }

    private var verificationCodeField: some View {
        labeledField(verificationNotice ?? "仅当邀请码有效时，系统才会发送验证码") {
            TextField("6 位数字", text: $verificationCode)
                .keyboardType(.numberPad)
                .textContentType(.oneTimeCode)
                .brandInput()
                .disabled(busy || sendingCode)
                .onChange(of: verificationCode) { _, newValue in
                    let digits = String(newValue.filter { $0.isNumber }.prefix(6))
                    if digits != newValue { verificationCode = digits }
                    error = nil
                }
        }
    }

    private var passwordField: some View {
        labeledField(registering ? "密码（至少 15 位）" : "密码") {
            HStack(spacing: 8) {
                Group {
                    if showPassword {
                        TextField("密码", text: $password)
                    } else {
                        SecureField("密码", text: $password)
                    }
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textContentType(registering ? .newPassword : .password)
                .disabled(busy || sendingCode)
                .onChange(of: password) { _, newValue in
                    if newValue.count > 256 { password = String(newValue.prefix(256)) }
                }
                Button(showPassword ? "隐藏" : "显示") { showPassword.toggle() }
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Brand.primary)
                    .disabled(busy || sendingCode)
            }
            .brandInput()
        }
    }

    private var confirmPasswordField: some View {
        labeledField("再次输入密码") {
            SecureField("再次输入密码", text: $confirmPassword)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textContentType(.newPassword)
                .brandInput()
                .disabled(busy || sendingCode)
                .onChange(of: confirmPassword) { _, newValue in
                    if newValue.count > 256 { confirmPassword = String(newValue.prefix(256)) }
                }
        }
    }

    private func labeledField<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.caption)
                .foregroundStyle(Brand.onSurfaceVariant)
            content()
        }
    }

    private var sendCodeButton: some View {
        Button {
            sendVerificationCode()
        } label: {
            Group {
                if sendingCode {
                    ProgressView().tint(Brand.onPrimary)
                } else {
                    Text(cooldown > 0 ? "\(cooldown) 秒后可重新申请" : "申请邮箱验证码")
                        .font(.subheadline.weight(.semibold))
                }
            }
            .frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.borderedProminent)
        .tint(Brand.primary)
        .disabled(busy || sendingCode || cooldown > 0)
    }

    private var submitButton: some View {
        Button {
            submit()
        } label: {
            Group {
                if busy {
                    ProgressView().tint(Brand.onPrimary)
                } else {
                    Text(registering ? "注册并连接" : "登录并连接")
                        .font(.headline)
                }
            }
            .frame(maxWidth: .infinity, minHeight: 50)
        }
        .buttonStyle(.borderedProminent)
        .tint(Brand.primary)
        .disabled(busy || sendingCode || serverUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
    }

    private var footer: some View {
        Text("首次使用需要联网登录。成功登录后可离线录音、查看已缓存的资料，联网后继续同步。每台手机绑定一个账号，重新登录仍保留原资料归属。")
            .font(.footnote)
            .foregroundStyle(Brand.onSurfaceVariant)
            .fixedSize(horizontal: false, vertical: true)
    }

    #if DEBUG
    private var debugSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("开发连接选项（仅 Debug）")
                .font(.caption2)
                .foregroundStyle(Brand.onSurfaceVariant)
            labeledField("服务器地址") {
                TextField(APIClient.defaultServerUrl, text: $serverUrl)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .brandInput()
                    .disabled(busy || sendingCode)
            }
            labeledField("设备名称") {
                TextField("我的 iPhone", text: $deviceName)
                    .brandInput()
                    .disabled(busy || sendingCode)
                    .onChange(of: deviceName) { _, newValue in
                        if newValue.count > 40 { deviceName = String(newValue.prefix(40)) }
                    }
            }
        }
    }
    #endif

    // MARK: - Actions

    private var registrationIdentity: String {
        email.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            + "|"
            + inviteCode.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func switchMode(_ toRegister: Bool) {
        registering = toRegister
        error = nil
        password = ""
        confirmPassword = ""
    }

    private func invalidateVerification() {
        verificationCode = ""
        verificationSentFor = nil
        verificationNotice = nil
        cooldown = 0
        cooldownToken = UUID()
    }

    private func startCooldown() {
        cooldown = 60
        let token = UUID()
        cooldownToken = token
        Task { @MainActor in
            while cooldown > 0, cooldownToken == token {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if cooldownToken == token { cooldown -= 1 }
            }
        }
    }

    private func sendVerificationCode() {
        guard !busy, !sendingCode else { return }
        let cleanEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanInvite = inviteCode.trimmingCharacters(in: .whitespacesAndNewlines)
        if let problem = APIClient.validateServerUrl(serverUrl) { error = problem; return }
        guard AccountValidation.isEmail(cleanEmail) else { error = "请输入有效的邮箱地址"; return }
        guard cleanInvite.count >= 16 else { error = "请填写管理员提供的完整邀请"; return }

        error = nil
        sendingCode = true
        progress = "正在申请验证码…"
        let base = APIClient.normalizeServerUrl(serverUrl)
        let identity = registrationIdentity
        Task { @MainActor in
            defer {
                sendingCode = false
                progress = nil
            }
            do {
                try await model.api.requestRegistrationCode(serverUrl: base, inviteCode: cleanInvite, email: cleanEmail)
                verificationSentFor = identity
                verificationCode = ""
                verificationNotice = "如果邀请码有效，请查收验证码。"
                startCooldown()
            } catch {
                self.error = error.friendlyMessage
            }
        }
    }

    private func submit() {
        guard !busy, !sendingCode else { return }
        let cleanEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanInvite = inviteCode.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanDevice = deviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        let base = APIClient.normalizeServerUrl(serverUrl)

        if let problem = APIClient.validateServerUrl(serverUrl) { error = problem; return }
        guard !cleanDevice.isEmpty else { error = "请填写设备名称"; return }
        guard AccountValidation.isEmail(cleanEmail) else { error = "请输入有效的邮箱地址"; return }
        guard !password.isEmpty else { error = "请输入密码"; return }
        if registering {
            guard password.count >= 15 else { error = "密码至少需要 15 位"; return }
            guard password == confirmPassword else { error = "两次输入的密码不一致"; return }
            guard cleanInvite.count >= 16 else { error = "请填写管理员提供的完整邀请"; return }
            guard verificationSentFor == registrationIdentity else {
                error = "请先申请验证码；如果邀请码有效，请查收邮件"
                return
            }
            guard verificationCode.count == 6, verificationCode.allSatisfy({ $0.isNumber }) else {
                error = "请输入邮件中的 6 位验证码"
                return
            }
            guard AccountValidation.sanitizeNickname(nickname) != nil else {
                error = "请填写 1–32 个字符的昵称，无需真实姓名"
                return
            }
        } else {
            error = nil
        }

        let submittedPassword = password
        let submittedCode = verificationCode
        let submittedNickname = nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        let isRegistering = registering

        busy = true
        progress = isRegistering ? "正在创建账号…" : "正在登录…"
        Task { @MainActor in
            do {
                if isRegistering {
                    try await model.registerAndPair(
                        serverUrl: base,
                        inviteCode: cleanInvite,
                        email: cleanEmail,
                        password: submittedPassword,
                        verificationCode: submittedCode,
                        displayName: submittedNickname,
                        deviceName: cleanDevice,
                        deviceKind: "main"
                    )
                } else {
                    try await model.loginAndPair(
                        serverUrl: base,
                        email: cleanEmail,
                        password: submittedPassword,
                        deviceName: cleanDevice,
                        deviceKind: "main"
                    )
                }
            } catch {
                self.error = error.friendlyMessage
            }
            password = ""
            confirmPassword = ""
            busy = false
            progress = nil
        }
    }
}
