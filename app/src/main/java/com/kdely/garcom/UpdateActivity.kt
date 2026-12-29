package com.kdely.garcom

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsBike
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

private val UpdateRed = Color(0xFFD72638)
private val UpdateGreen = Color(0xFF16883D)
private val UpdateInk = Color(0xFF171717)

private sealed interface UpdateScreenState {
    data object PermissionNeeded : UpdateScreenState
    data class Downloading(val downloaded: Long, val total: Long) : UpdateScreenState
    data class Ready(val apk: File) : UpdateScreenState
    data class Error(val message: String) : UpdateScreenState
}

/**
 * Tela de atualizacao com retorno visual.
 *
 * Antes esta activity nao desenhava nada (sem setContent): ao tocar em
 * "Baixar atualizacao" o app abria uma tela branca enquanto baixava em
 * silencio e fechava sem dizer nada se desse erro. Agora mostra permissao,
 * progresso do download, erro com tentar de novo e o botao de instalar.
 */
class UpdateActivity : ComponentActivity() {
    private var state by mutableStateOf<UpdateScreenState>(UpdateScreenState.Downloading(0L, 0L))
    private var downloadJob: Job? = null
    private var apkUrl: String = ""
    private var versionCode: Long = 0L
    private var installerOpened = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent?.data
        apkUrl = data?.getQueryParameter("apk").orEmpty()
        versionCode = data?.getQueryParameter("version_code")?.toLongOrNull() ?: 0L

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = UpdateRed)) {
                UpdateScreen(
                    state = state,
                    onAllowInstall = { ApkUpdateInstaller.openInstallPermissionSettings(this) },
                    onInstall = { openInstaller() },
                    onRetry = { startDownload() },
                    onClose = { finish() }
                )
            }
        }

        if (apkUrl.isBlank() || versionCode <= 0L) {
            state = UpdateScreenState.Error("Link de atualização inválido. Volte e toque em Verificar atualizações de novo.")
            return
        }
        refreshPermissionAndStart()
    }

    override fun onResume() {
        super.onResume()
        // Voltou da tela de permissao do Android: se liberou, baixa sozinho.
        if (state is UpdateScreenState.PermissionNeeded) refreshPermissionAndStart()
    }

    private fun refreshPermissionAndStart() {
        if (apkUrl.isBlank() || versionCode <= 0L) return
        if (!ApkUpdateInstaller.canInstallPackages(this)) {
            state = UpdateScreenState.PermissionNeeded
            return
        }
        if (state !is UpdateScreenState.Ready && downloadJob?.isActive != true) startDownload()
    }

    private fun startDownload() {
        if (downloadJob?.isActive == true) return
        if (!ApkUpdateInstaller.canInstallPackages(this)) {
            state = UpdateScreenState.PermissionNeeded
            return
        }
        state = UpdateScreenState.Downloading(0L, 0L)
        downloadJob = lifecycleScope.launch {
            runCatching {
                ApkUpdateInstaller.download(
                    this@UpdateActivity,
                    AppUpdate(
                        versionCode = versionCode,
                        versionName = versionCode.toString(),
                        downloadUrl = apkUrl,
                        mandatory = false,
                        notes = null
                    )
                ) { downloaded, total ->
                    state = UpdateScreenState.Downloading(downloaded, total)
                }
            }.onSuccess { apk ->
                state = UpdateScreenState.Ready(apk)
                // Abre o instalador uma vez; se cancelar, o botao continua na tela.
                if (!installerOpened) openInstaller()
            }.onFailure { error ->
                state = UpdateScreenState.Error(
                    error.message ?: "Não foi possível baixar a atualização. Confira a internet e tente de novo."
                )
            }
        }
    }

    private fun openInstaller() {
        val ready = state as? UpdateScreenState.Ready ?: return
        installerOpened = true
        runCatching { ApkUpdateInstaller.install(this, ready.apk) }
            .onFailure {
                state = UpdateScreenState.Error(
                    "Download concluído, mas o instalador não abriu. Toque em Tentar de novo."
                )
            }
    }
}

@Composable
private fun UpdateScreen(
    state: UpdateScreenState,
    onAllowInstall: () -> Unit,
    onInstall: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF1B1B22), UpdateInk, Color(0xFF2A0E14))))
            .padding(horizontal = 24.dp, vertical = 32.dp),
        Arrangement.Center,
        Alignment.CenterHorizontally
    ) {
        Surface(shape = RoundedCornerShape(28.dp), color = UpdateRed, shadowElevation = 10.dp) {
            Icon(
                Icons.Default.DirectionsBike,
                null,
                tint = Color.White,
                modifier = Modifier.padding(18.dp).size(52.dp)
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "Atualização do Kdely Garçom",
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        Card(
            shape = RoundedCornerShape(24.dp),
            elevation = CardDefaults.cardElevation(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                when (state) {
                    UpdateScreenState.PermissionNeeded -> {
                        Text(
                            "Falta permitir a instalação",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            "O Android pede sua permissão para o Kdely instalar a atualização. Toque abaixo, ative \"Permitir desta fonte\" e volte — o download começa sozinho.",
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onAllowInstall,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = UpdateRed),
                            modifier = Modifier.fillMaxWidth().height(52.dp)
                        ) { Text("Permitir instalação", fontWeight = FontWeight.Bold) }
                    }
                    is UpdateScreenState.Downloading -> {
                        Text(
                            "Baixando atualização...",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        if (state.total > 0L) {
                            val fraction = (state.downloaded.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { fraction },
                                color = UpdateRed,
                                modifier = Modifier.fillMaxWidth().height(10.dp)
                            )
                            Text(
                                "${(fraction * 100).toInt()}%  •  ${formatMb(state.downloaded)} de ${formatMb(state.total)}",
                                fontWeight = FontWeight.Bold
                            )
                        } else {
                            LinearProgressIndicator(
                                color = UpdateRed,
                                modifier = Modifier.fillMaxWidth().height(10.dp)
                            )
                            Text(
                                if (state.downloaded > 0L) "${formatMb(state.downloaded)} baixados" else "Conectando...",
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text("Não feche o app durante o download.", textAlign = TextAlign.Center)
                    }
                    is UpdateScreenState.Ready -> {
                        Icon(
                            Icons.Default.CheckCircle,
                            null,
                            tint = UpdateGreen,
                            modifier = Modifier.size(48.dp)
                        )
                        Text(
                            "Download concluído",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            "Toque em instalar e confirme no Android. Se o instalador não abrir, toque de novo.",
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onInstall,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = UpdateGreen),
                            modifier = Modifier.fillMaxWidth().height(52.dp)
                        ) { Text("Instalar atualização", fontWeight = FontWeight.Bold) }
                    }
                    is UpdateScreenState.Error -> {
                        Icon(
                            Icons.Default.ErrorOutline,
                            null,
                            tint = UpdateRed,
                            modifier = Modifier.size(48.dp)
                        )
                        Text(
                            "Não deu para atualizar",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(state.message, textAlign = TextAlign.Center)
                        Button(
                            onRetry,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = UpdateRed),
                            modifier = Modifier.fillMaxWidth().height(52.dp)
                        ) { Text("Tentar de novo", fontWeight = FontWeight.Bold) }
                    }
                }
                OutlinedButton(
                    onClose,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) { Text("Fechar") }
            }
        }
    }
}

private fun formatMb(bytes: Long): String =
    String.format(Locale("pt", "BR"), "%.1f MB", bytes / 1_048_576.0)
