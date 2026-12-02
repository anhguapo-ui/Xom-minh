package app.tvgon

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executors

/**
 * Máy chủ web nhỏ chạy trên tivi để nhận ảnh từ điện thoại trong cùng mạng WiFi.
 * Chỉ chạy khi menu "Gửi ảnh" đang mở; đường dẫn có mã [pin] để người khác trong mạng không gửi bừa.
 * Không dùng thư viện Android nên chạy thử được trên máy tính.
 */
class PhotoServer(
    private val pin: String,
    private val tempDir: File,
    /** Lưu một ảnh vừa nhận (file tạm). Trả về false nếu không lưu được hoặc đã đủ ảnh. */
    private val onPhoto: (File) -> Boolean,
    /** Số ảnh nền hiện có. */
    private val photoCount: () -> Int
) {
    private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(2)
    var port = 0
        private set

    fun start(): Boolean {
        for (p in 8080..8090) {
            try {
                server = ServerSocket(p)
                port = p
                break
            } catch (e: Exception) {
                // Cổng bận, thử cổng sau.
            }
        }
        val s = server ?: return false
        Thread {
            while (!s.isClosed) {
                val client = try {
                    s.accept()
                } catch (e: SocketException) {
                    break
                } catch (e: Exception) {
                    continue
                }
                pool.execute { handle(client) }
            }
        }.apply { isDaemon = true }.start()
        return true
    }

    fun stop() {
        try {
            server?.close()
        } catch (e: Exception) {
            // Đã đóng.
        }
        server = null
        pool.shutdownNow()
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 30_000
            try {
                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readLine(input) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    val i = line.indexOf(':')
                    if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
                }
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0]
                val path = parts[1].substringBefore('?')
                val out = s.getOutputStream()
                when {
                    method == "GET" && (path == "/$pin" || path == "/$pin/") ->
                        respond(out, 200, "text/html; charset=utf-8", page().toByteArray())
                    method == "POST" && path == "/$pin/upload" -> upload(input, headers, out)
                    else -> respond(out, 404, "text/plain; charset=utf-8", "Sai địa chỉ. Hãy xem địa chỉ hiện trên tivi.".toByteArray())
                }
            } catch (e: Exception) {
                // Kết nối lỗi giữa chừng: bỏ qua.
            }
        }
    }

    private fun upload(input: InputStream, headers: Map<String, String>, out: OutputStream) {
        val length = headers["content-length"]?.toLongOrNull() ?: -1L
        if (length <= 0 || length > MAX_BYTES) {
            respond(out, 413, "application/json", """{"ok":false,"error":"Ảnh quá lớn"}""".toByteArray())
            return
        }
        tempDir.mkdirs()
        val tmp = File.createTempFile("upload", ".img", tempDir)
        try {
            tmp.outputStream().use { file ->
                val buf = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) break
                    file.write(buf, 0, n)
                    left -= n
                }
                if (left > 0) {
                    respond(out, 400, "application/json", """{"ok":false,"error":"Gửi chưa xong"}""".toByteArray())
                    return
                }
            }
            val ok = onPhoto(tmp)
            val body = """{"ok":$ok,"count":${photoCount()},"max":$MAX_PHOTOS}"""
            respond(out, if (ok) 200 else 422, "application/json", body.toByteArray())
        } finally {
            tmp.delete()
        }
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val status = when (code) {
            200 -> "OK"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            422 -> "Unprocessable Entity"
            else -> "Bad Request"
        }
        val head = "HTTP/1.1 $code $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray())
        out.write(body)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) return null
        }
    }

    /** Trang web cho điện thoại: chọn ảnh, thu nhỏ ngay trên điện thoại rồi gửi từng ảnh. */
    private fun page(): String = PAGE.replace("__PIN__", pin).replace("__MAX__", MAX_PHOTOS.toString())

    companion object {
        const val MAX_PHOTOS = 40
        private const val MAX_BYTES = 25L * 1024 * 1024

        /** Địa chỉ IPv4 của tivi trong mạng nhà (WiFi hoặc dây mạng). */
        fun localIp(): String? = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
                ?.hostAddress
        } catch (e: Exception) {
            null
        }

        private val PAGE = """
<!doctype html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Gửi ảnh lên tivi</title>
<style>
  body { margin: 0; font-family: system-ui, sans-serif; background: #111827; color: #f9fafb; }
  main { max-width: 520px; margin: 0 auto; padding: 24px 16px 40px; }
  h1 { font-size: 24px; margin: 0 0 8px; }
  p { color: #cbd5e1; line-height: 1.5; }
  label.pick { display: block; margin: 20px 0; padding: 22px; border-radius: 16px; background: #2563eb;
    color: #fff; font-size: 20px; font-weight: 600; text-align: center; }
  input[type=file] { display: none; }
  #status { font-size: 18px; margin: 12px 0; min-height: 1.4em; }
  #bar { height: 10px; background: #374151; border-radius: 6px; overflow: hidden; }
  #fill { height: 100%; width: 0; background: #22c55e; transition: width .2s; }
  #thumbs { display: grid; grid-template-columns: repeat(4, 1fr); gap: 6px; margin-top: 16px; }
  #thumbs img { width: 100%; aspect-ratio: 1; object-fit: cover; border-radius: 8px; }
</style>
</head>
<body>
<main>
  <h1>Gửi ảnh lên tivi</h1>
  <p>Chọn ảnh gia đình trong điện thoại. Ảnh đi thẳng tới tivi qua WiFi trong nhà, không lên mạng ngoài. Tivi giữ tối đa __MAX__ ảnh.</p>
  <label class="pick">Chọn ảnh<input id="files" type="file" accept="image/*" multiple></label>
  <div id="status"></div>
  <div id="bar"><div id="fill"></div></div>
  <div id="thumbs"></div>
</main>
<script>
var statusEl = document.getElementById('status');
var fill = document.getElementById('fill');
var thumbs = document.getElementById('thumbs');

function shrink(file) {
  // Thu nhỏ còn tối đa 1920 điểm ảnh để gửi nhanh; trình duyệt tự xoay đúng chiều ảnh.
  return new Promise(function (resolve) {
    var img = new Image();
    var url = URL.createObjectURL(file);
    img.onload = function () {
      var scale = Math.min(1, 1920 / Math.max(img.naturalWidth, img.naturalHeight));
      var c = document.createElement('canvas');
      c.width = Math.round(img.naturalWidth * scale);
      c.height = Math.round(img.naturalHeight * scale);
      c.getContext('2d').drawImage(img, 0, 0, c.width, c.height);
      URL.revokeObjectURL(url);
      c.toBlob(function (b) { resolve(b || file); }, 'image/jpeg', 0.88);
    };
    img.onerror = function () { URL.revokeObjectURL(url); resolve(file); };
    img.src = url;
  });
}

document.getElementById('files').addEventListener('change', async function (e) {
  var files = Array.prototype.slice.call(e.target.files);
  var sent = 0, failed = 0;
  for (var i = 0; i < files.length; i++) {
    statusEl.textContent = 'Đang gửi ảnh ' + (i + 1) + ' / ' + files.length + '...';
    try {
      var blob = await shrink(files[i]);
      var res = await fetch('/__PIN__/upload', { method: 'POST', headers: { 'Content-Type': 'image/jpeg' }, body: blob });
      var data = await res.json();
      if (data.ok) {
        sent++;
        var t = document.createElement('img');
        t.src = URL.createObjectURL(blob);
        thumbs.appendChild(t);
      } else {
        failed++;
        if (data.count >= data.max) { statusEl.textContent = 'Tivi đã đủ ' + data.max + ' ảnh.'; break; }
      }
    } catch (err) {
      failed++;
    }
    fill.style.width = Math.round((i + 1) * 100 / files.length) + '%';
  }
  fill.style.width = '100%';
  statusEl.textContent = 'Xong! Đã gửi ' + sent + ' ảnh' + (failed ? ', ' + failed + ' ảnh lỗi' : '') + '. Có thể chọn thêm.';
  e.target.value = '';
});
</script>
</body>
</html>
""".trimIndent()
    }
}
