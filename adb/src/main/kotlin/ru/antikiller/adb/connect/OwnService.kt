package ru.antikiller.adb.connect

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket

/**
 * В сети могут быть и другие телефоны с отладкой по Wi-Fi. Своей считается только служба, адрес
 * которой принадлежит интерфейсу этого телефона.
 */
internal fun isOwnService(service: Collection<InetAddress>, own: Collection<InetAddress>): Boolean =
    service.any { found -> own.any { it.address.contentEquals(found.address) } }

internal fun ownAddresses(): List<InetAddress> =
    runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
        .flatMap { it.inetAddresses.toList() }

/**
 * Занят ли порт на этом телефоне. Проверяется попыткой занять его, а не подключением: лишнее
 * подключение сервер сопряжения посчитал бы неудачной попыткой ввода кода.
 */
internal fun isListening(port: Int): Boolean =
    try {
        ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", port), 1) }
        false
    } catch (_: IOException) {
        true
    }
