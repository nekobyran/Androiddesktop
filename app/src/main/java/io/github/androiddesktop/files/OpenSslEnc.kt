package io.github.androiddesktop.files

import io.github.androiddesktop.DesktopCoreNative
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * OpenSSL enc -aes-256-cbc -pbkdf2 -iter 10000 -md sha256 with an 8-byte salt.
 * CBC has no authentication. Valid padding does not prove a correct password or intact data.
 */
internal object OpenSslEnc {
    private val magic = "Salted__".toByteArray(Charsets.US_ASCII)

    fun convert(
        source: File,
        target: File,
        password: String,
        encrypt: Boolean,
        progress: DesktopCoreNative.ArchiveProgress
    ) {
        require(password.isNotEmpty()) { "请输入密码" }
        val total = source.length()
        var done = 0L
        fun checkProgress() {
            if (!progress.onProgress(done, total)) throw IOException("已取消")
        }

        checkProgress()
        val buffer = ByteArray(65536)
        val temp = File.createTempFile(".openssl-", ".tmp", target.absoluteFile.parentFile)
        try {
            DataInputStream(source.inputStream()).use { input ->
                val salt = ByteArray(8)
                if (encrypt) {
                    SecureRandom().nextBytes(salt)
                } else {
                    val header = ByteArray(magic.size)
                    input.readFully(header)
                    if (!header.contentEquals(magic)) throw IOException("缺少 OpenSSL Salted__ 文件头")
                    input.readFully(salt)
                    done = (header.size + salt.size).toLong()
                    if (total <= done || (total - done) % 16L != 0L) {
                        throw IOException("AES-CBC 密文长度无效")
                    }
                }
                val cipher = initCipher(password, salt, encrypt)
                temp.outputStream().use { output ->
                    if (encrypt) {
                        output.write(magic)
                        output.write(salt)
                    }
                    while (true) {
                        checkProgress()
                        val count = input.read(buffer)
                        if (count < 0) break
                        cipher.update(buffer, 0, count)?.let { output.write(it) }
                        done += count
                    }
                    try {
                        output.write(cipher.doFinal())
                    } catch (e: BadPaddingException) {
                        throw IOException("密码错误或密文已损坏", e)
                    }
                }
            }

            checkProgress()
            val destination = Files.newOutputStream(target.toPath(), CREATE_NEW, WRITE)
            var complete = false
            try {
                destination.use { output ->
                    temp.inputStream().use { input ->
                        while (true) {
                            checkProgress()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
                complete = true
            } finally {
                if (!complete) Files.deleteIfExists(target.toPath())
            }
        } finally {
            Files.deleteIfExists(temp.toPath())
        }
    }

    private fun initCipher(password: String, salt: ByteArray, encrypt: Boolean): Cipher {
        val spec = PBEKeySpec(password.toCharArray(), salt, 10000, 384)
        val material = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val mode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
            cipher.init(mode, SecretKeySpec(material, 0, 32, "AES"), IvParameterSpec(material, 32, 16))
            return cipher
        } finally {
            material.fill(0)
        }
    }
}
