package com.cinubo

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

private data class DeviceChallenge(
    val selector: String,
    val userCode: String,
    val expiresIn: Long,
    val interval: Long,
    val session: CinuboSession,
)

object CinuboAuth {
    fun showSettings(context: Context) {
        val mainHandler = Handler(Looper.getMainLooper())
        val cancelled = AtomicBoolean(false)
        val challengeRef = AtomicReference<DeviceChallenge?>(null)
        var worker: Thread? = null

        val hasSession = CinuboSessionStore.get()?.cookies?.containsKey("seriesly_session") == true
        val dialog = AlertDialog.Builder(context)
            .setTitle("Cinubo · Acceso por dispositivo")
            .setMessage(
                if (hasSession) {
                    "Sesión iniciada. Puedes renovarla con «Generar código» o cerrarla."
                } else {
                    "Pulsa «Generar código» para vincular Cinubo con tu cuenta desde el navegador."
                },
            )
            .setPositiveButton("Generar código", null)
            .setNeutralButton("Cerrar sesión", null)
            .setNegativeButton("Cerrar", null)
            .create()

        dialog.setOnShowListener {
            val logoutButton = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            logoutButton.visibility = if (hasSession) View.VISIBLE else View.GONE
            logoutButton.setOnClickListener {
                CinuboSessionStore.clear()
                logoutButton.visibility = View.GONE
                dialog.setMessage("Sesión cerrada. Pulsa «Generar código» para vincular de nuevo.")
            }
            val startButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            startButton.setOnClickListener {
                if (challengeRef.get() != null) {
                    cancelled.set(true)
                    val active = challengeRef.get()
                    challengeRef.set(null)
                    startButton.isEnabled = false
                    if (active != null) {
                        Thread {
                            try {
                                runBlocking {
                                    cinuboPostForm(
                                        "/acceso/dispositivo/cancelar",
                                        mapOf("selector" to active.selector),
                                        session = active.session,
                                    )
                                }
                            } catch (_: Exception) {
                            }
                        }.start()
                    }
                    mainHandler.post {
                        dialog.setMessage("Vinculación cancelada.")
                        startButton.text = "Generar código"
                        startButton.isEnabled = true
                    }
                    return@setOnClickListener
                }

                cancelled.set(false)
                startButton.isEnabled = false
                startButton.text = "Cancelar"
                mainHandler.post { dialog.setMessage("Generando código de dispositivo…") }

                worker = Thread {
                    try {
                        val session = runBlocking { cinuboFetchSession() }
                        val response = runBlocking {
                            cinuboPostJson("/acceso/dispositivo", "{}", session = session)
                        }
                        val json = JSONObject(response)
                        val challenge = DeviceChallenge(
                            selector = json.optString("selector"),
                            userCode = json.optString("user_code"),
                            expiresIn = json.optLong("expires_in", 600L),
                            interval = json.optLong("interval", 5L).coerceAtLeast(2L),
                            session = session,
                        )
                        if (challenge.selector.isBlank() || challenge.userCode.isBlank()) {
                            val detail = json.optString("message").takeIf { it.isNotBlank() }
                            mainHandler.post {
                                dialog.setMessage(
                                    "No se pudo generar el código. Inténtalo de nuevo." +
                                        if (detail != null) " ($detail)" else "",
                                )
                                startButton.text = "Generar código"
                                startButton.isEnabled = true
                            }
                            return@Thread
                        }
                        challengeRef.set(challenge)
                        mainHandler.post {
                            dialog.setMessage(
                                "Código: ${challenge.userCode}\n\n" +
                                    "Abre https://cinubo.com/acceso/dispositivo en tu navegador, " +
                                    "inicia sesión y pulsa «Añadir dispositivo».\n\n" +
                                    "Esperando aprobación…",
                            )
                        }

                        val deadline = System.currentTimeMillis() + challenge.expiresIn * 1000L
                        while (!cancelled.get() && System.currentTimeMillis() < deadline) {
                            val status = runBlocking {
                                cinuboGetJson(
                                    "/acceso/dispositivo/estado?selector=${challenge.selector}",
                                    session = challenge.session,
                                )
                            }
                            val state = JSONObject(status).optString("status")
                            when (state) {
                                "approved" -> {
                                    val confirmed = runBlocking {
                                        cinuboConfirmSession(challenge.selector, challenge.session)
                                    }
                                    challengeRef.set(null)
                                    cancelled.set(true)
                                    mainHandler.post {
                                        if (confirmed) {
                                            logoutButton.visibility = View.VISIBLE
                                            dialog.setMessage("Sesión iniciada. Ya puedes explorar Cinubo.")
                                            startButton.text = "Listo"
                                            startButton.setOnClickListener { dialog.dismiss() }
                                        } else {
                                            dialog.setMessage("No se pudo guardar la sesión. Vuelve a generar el código.")
                                            startButton.text = "Generar código"
                                            startButton.isEnabled = true
                                        }
                                    }
                                    return@Thread
                                }
                                "cancelled", "expired", "rejected" -> {
                                    challengeRef.set(null)
                                    cancelled.set(true)
                                    mainHandler.post {
                                        dialog.setMessage("Solicitud $state. Pulsa «Generar código» para reintentar.")
                                        startButton.text = "Generar código"
                                        startButton.isEnabled = true
                                    }
                                    return@Thread
                                }
                            }
                            Thread.sleep(challenge.interval * 1000L)
                        }
                        if (!cancelled.get()) {
                            challengeRef.set(null)
                            mainHandler.post {
                                dialog.setMessage("El código ha caducado. Pulsa «Generar código» para reintentar.")
                                startButton.text = "Generar código"
                                startButton.isEnabled = true
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        challengeRef.set(null)
                        mainHandler.post {
                            dialog.setMessage("No se pudo conectar con Cinubo. Comprueba tu acceso e inténtalo de nuevo.")
                            startButton.text = "Generar código"
                            startButton.isEnabled = true
                        }
                    }
                }.apply { isDaemon = true }
                worker?.start()
            }
        }
        dialog.setOnDismissListener {
            cancelled.set(true)
            worker?.interrupt()
        }
        dialog.show()
    }
}
