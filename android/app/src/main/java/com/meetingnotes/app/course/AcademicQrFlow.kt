package com.meetingnotes.app.course

internal enum class AcademicQrPhase { CONNECTING, FETCHING, WAITING, SCANNED, COMPLETING, EXPIRED, FAILED }

/** A page may claim its QR entry once, including while JavaScript is still returning. */
internal data class AcademicQrFlow(
    val page: Int = 0,
    val phase: AcademicQrPhase = AcademicQrPhase.CONNECTING,
    val problem: String = "",
) {
    val busy: Boolean get() = phase in setOf(AcademicQrPhase.CONNECTING, AcademicQrPhase.FETCHING, AcademicQrPhase.COMPLETING)
    val status: String get() = when (phase) {
        AcademicQrPhase.CONNECTING -> "正在连接学校…"
        AcademicQrPhase.FETCHING -> "正在获取二维码…"
        AcademicQrPhase.WAITING -> "等待扫码"
        AcademicQrPhase.SCANNED -> "扫描成功，请在企业微信确认登录"
        AcademicQrPhase.COMPLETING -> "已确认，正在进入学校教务…"
        AcademicQrPhase.EXPIRED -> "二维码已过期，点击刷新重新获取。"
        AcademicQrPhase.FAILED -> problem
    }

    fun claimEntry(expectedPage: Int): AcademicQrFlow? =
        if (page == expectedPage && phase == AcademicQrPhase.CONNECTING) copy(phase = AcademicQrPhase.FETCHING) else null

    fun acceptsEntry(expectedPage: Int): Boolean = page == expectedPage && phase == AcademicQrPhase.FETCHING

    fun ready(expectedPage: Int): AcademicQrFlow =
        if (acceptsEntry(expectedPage)) copy(phase = AcademicQrPhase.WAITING) else this

    fun polled(expectedPage: Int, status: AcademicQrStatus): AcademicQrFlow {
        if (page != expectedPage || phase !in setOf(AcademicQrPhase.WAITING, AcademicQrPhase.SCANNED)) return this
        return copy(phase = when (status) {
            AcademicQrStatus.WAITING, AcademicQrStatus.CANCELED -> AcademicQrPhase.WAITING
            AcademicQrStatus.SCANNED -> AcademicQrPhase.SCANNED
            AcademicQrStatus.EXPIRED -> AcademicQrPhase.EXPIRED
            AcademicQrStatus.CONFIRMED -> AcademicQrPhase.COMPLETING
        }, problem = "")
    }

    fun failed(expectedPage: Int, message: String): AcademicQrFlow =
        if (page == expectedPage) copy(phase = AcademicQrPhase.FAILED, problem = message) else this
}
