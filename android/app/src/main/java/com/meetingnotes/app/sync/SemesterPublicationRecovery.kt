package com.meetingnotes.app.sync

import com.meetingnotes.app.course.SemesterPublicationController
import com.meetingnotes.app.data.PersonalSyncSessionChangedException
import com.meetingnotes.app.data.PersonalSyncTransportException
import com.meetingnotes.app.data.SemesterPublicationStorageUnavailableException
import com.meetingnotes.app.data.SemesterPublicationStoreException
import kotlinx.coroutines.CancellationException
import java.io.IOException

internal enum class SemesterPublicationRecoveryResult { FINISHED, RETRY }

/** Restarts the frozen, confirmed outbox request; never creates or adopts a timetable. */
internal suspend fun recoverConfirmedSemesterPublication(
    paired: Boolean,
    controller: () -> SemesterPublicationController,
): SemesterPublicationRecoveryResult {
    if (!paired) return SemesterPublicationRecoveryResult.FINISHED
    return try {
        when (controller().retry().status) {
            "retry", "request_failed" -> SemesterPublicationRecoveryResult.RETRY
            else -> SemesterPublicationRecoveryResult.FINISHED
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: PersonalSyncSessionChangedException) {
        SemesterPublicationRecoveryResult.FINISHED
    } catch (_: SemesterPublicationStorageUnavailableException) {
        SemesterPublicationRecoveryResult.FINISHED
    } catch (_: SemesterPublicationStoreException) {
        SemesterPublicationRecoveryResult.FINISHED
    } catch (error: PersonalSyncTransportException) {
        if (error.statusCode == 0 || error.statusCode == 408 || error.statusCode == 429 || error.statusCode in 500..599) {
            SemesterPublicationRecoveryResult.RETRY
        } else SemesterPublicationRecoveryResult.FINISHED
    } catch (_: IOException) {
        SemesterPublicationRecoveryResult.RETRY
    } catch (_: Exception) {
        SemesterPublicationRecoveryResult.FINISHED
    }
}
