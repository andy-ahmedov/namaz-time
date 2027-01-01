package ru.namaztime.tv.presentation

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import ru.namaztime.tv.repository.OPERATOR_IMAGE_MIME_TYPES
import ru.namaztime.tv.repository.OperatorImageReadPermission
import ru.namaztime.tv.repository.OperatorImageSelectionEnvironment
import ru.namaztime.tv.repository.OperatorImageSlot

internal enum class ExternalImageSelectionRoute {
    DOCUMENT,
    PHOTO,
    LEGACY_MEDIA_PERMISSION,
    MEDIA_PERMISSION,
}

internal data class PendingExternalImageSelection(
    val slot: OperatorImageSlot,
    val route: ExternalImageSelectionRoute,
    val id: String = UUID.randomUUID().toString(),
    val resultReceived: Boolean = false,
    val cancelled: Boolean = false,
) {
    companion object {
        val Saver = listSaver<PendingExternalImageSelection?, String>(
            // A delivered URI is deliberately memory-only. A second recreation
            // cancels that work instead of restoring a request with no result.
            save = {
                if (it == null || it.resultReceived) emptyList()
                else listOf(it.id, it.slot.name, it.route.name, if (it.cancelled) "cancelled" else "pending")
            },
            restore = { values ->
                if (values.size != 4) null else {
                    val id = values[0].takeIf {
                        it.length == 36 && runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)
                    }
                    val slot = OperatorImageSlot.entries.find { it.name == values[1] }
                    val route = ExternalImageSelectionRoute.entries.find { it.name == values[2] }
                    val cancelled = when (values[3]) {
                        "pending" -> false
                        "cancelled" -> true
                        else -> null
                    }
                    if (id == null || slot == null || route == null || cancelled == null) null
                    else PendingExternalImageSelection(slot, route, id, cancelled = cancelled)
                }
            },
        )
    }
}

internal sealed interface ExternalImageSelectionResult {
    data class Image(val uri: Uri?) : ExternalImageSelectionResult
    data class Permission(val granted: Boolean) : ExternalImageSelectionResult
    data object LaunchFailed : ExternalImageSelectionResult
    data object ReadFailed : ExternalImageSelectionResult
}

/** The caller keys this composition by the saved interaction ID. */
@Composable
internal fun ExternalImageSelection(
    request: PendingExternalImageSelection,
    preferencesController: OperatorPreferencesReadController,
    environment: OperatorImageSelectionEnvironment,
    onReceived: () -> Unit,
    onInvalidated: () -> Unit,
    onComplete: (ExternalImageSelectionResult) -> Unit,
) {
    var launched by rememberSaveable { mutableStateOf(false) }
    var result by remember { mutableStateOf<ExternalImageSelectionResult?>(null) }
    fun receive(value: ExternalImageSelectionResult) {
        if (result != null) return
        onReceived()
        result = if (request.cancelled || preferencesController.state.value is OperatorPreferencesReadState.ReadError) {
            ExternalImageSelectionResult.ReadFailed
        } else {
            value
        }
    }

    LaunchedEffect(request.id, preferencesController) {
        // The external activity can stop normal UI collection. Keep guarding
        // its outstanding result even if a read failure recovers in the background.
        preferencesController.state.collect { state ->
            if (state is OperatorPreferencesReadState.ReadError) onInvalidated()
        }
    }

    val launch: () -> Unit = when (request.route) {
        ExternalImageSelectionRoute.DOCUMENT -> {
            val launcher = rememberLauncherForActivityResult(remember { ActivityResultContracts.OpenDocument() }) {
                receive(ExternalImageSelectionResult.Image(it))
            }
            fun() { launcher.launch(OPERATOR_IMAGE_MIME_TYPES) }
        }
        ExternalImageSelectionRoute.PHOTO -> {
            val launcher = rememberLauncherForActivityResult(remember { ActivityResultContracts.PickVisualMedia() }) {
                receive(ExternalImageSelectionResult.Image(it))
            }
            fun() { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        }
        ExternalImageSelectionRoute.LEGACY_MEDIA_PERMISSION,
        ExternalImageSelectionRoute.MEDIA_PERMISSION -> {
            val launcher = rememberLauncherForActivityResult(remember { ActivityResultContracts.RequestPermission() }) {
                receive(ExternalImageSelectionResult.Permission(it))
            }
            val permission = if (request.route == ExternalImageSelectionRoute.MEDIA_PERMISSION) {
                OperatorImageReadPermission.MEDIA_IMAGES
            } else {
                OperatorImageReadPermission.LEGACY_MEDIA_IMAGES
            }
            fun() { launcher.launch(environment.permissionName(permission)) }
        }
    }
    LaunchedEffect(request.id, request.cancelled) {
        if (!launched) {
            if (request.cancelled) {
                onComplete(ExternalImageSelectionResult.ReadFailed)
                return@LaunchedEffect
            }
            val ready = preferencesController.state.first { it !is OperatorPreferencesReadState.Loading }
            if (ready !is OperatorPreferencesReadState.Ready) {
                onComplete(ExternalImageSelectionResult.ReadFailed)
                return@LaunchedEffect
            }
            // Permission contracts can return synchronously from launch().
            launched = true
            try {
                launch()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                receive(ExternalImageSelectionResult.LaunchFailed)
            }
        }
        // An already launched, cancelled request stays registered until its
        // result arrives. Discard it on receipt instead of leaving a URI queued in
        // ActivityResultRegistry after unregistering the old interaction.
    }
    LaunchedEffect(result, preferencesController, request.cancelled) {
        val delivered = result ?: return@LaunchedEffect
        if (request.cancelled || delivered == ExternalImageSelectionResult.ReadFailed) {
            onComplete(ExternalImageSelectionResult.ReadFailed)
            return@LaunchedEffect
        }
        // register() may immediately replay a result before the fresh process
        // has read DataStore. Never import/query using unknown preferences.
        val ready = preferencesController.state.first { it !is OperatorPreferencesReadState.Loading }
        onComplete(if (ready is OperatorPreferencesReadState.Ready) delivered else ExternalImageSelectionResult.ReadFailed)
    }
}
