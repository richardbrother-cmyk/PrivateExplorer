package com.privateexplorer.app.vault

import java.io.InterruptedIOException
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.ClosedChannelException

object InterruptSafe {
    /**
     * Ejecuta una lectura de canal que puede ser cancelada interrumpiendo el hilo.
     *
     * Un FileChannel interrumpido lanza ClosedByInterruptException y deja el hilo marcado como
     * interrumpido. El reproductor reutiliza ese hilo para la carga siguiente, que fallaría nada
     * más empezar. Aquí la cancelación se convierte en InterruptedIOException (lo que el
     * reproductor espera) y el hilo queda limpio.
     */
    inline fun <T> io(block: () -> T): T {
        try {
            return block()
        } catch (e: ClosedByInterruptException) {
            Thread.interrupted()
            throw InterruptedIOException("Lectura cancelada")
        } catch (e: ClosedChannelException) {
            // Canal cerrado por otro hilo a raíz de la misma cancelación.
            if (Thread.interrupted()) throw InterruptedIOException("Lectura cancelada")
            throw e
        }
    }
}
