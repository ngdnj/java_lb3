import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.HttpRetryException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Future;

class Download implements Runnable {
    private static final int MAX_ATTEMPTS = 3;

    private final URL url;
    private final Path target;
    private Future<?> future;
    private volatile long received;
    private volatile long size = -1;
    private volatile int attempt;
    private volatile String status = "В очереди";
    private volatile boolean cancelled;
    private boolean finished;
    private boolean success;

    Download(URL url, Path target) {
        this.url = url;
        this.target = target;
    }

    void setFuture(Future<?> future) {
        this.future = future;
    }

    synchronized boolean cancel() {
        if (finished || cancelled) {
            return false;
        }
        cancelled = true;
        future.cancel(true);
        return true;
    }

    boolean isCancelled() {
        return cancelled;
    }

    boolean isSuccess() {
        return success;
    }

    String progress() {
        long bytes = received;
        long total = size;
        String amount = bytes + " байт";
        if (total > 0) {
            amount += " (" + (int) (100.0 * bytes / total) + "%)";
        }
        return target.getFileName() + " | " + (cancelled ? "Отменено" : status)
                + " | " + amount + " | попыток: " + attempt;
    }

    String reportLine() {
        return progress() + " | " + url;
    }

    @Override
    public void run() {
        Path temp = null;
        try {
            temp = Files.createTempFile(target.getParent(), "download-", ".part");
            for (int i = 1; i <= MAX_ATTEMPTS && !cancelled; i++) {
                received = 0;
                size = -1;
                attempt = i;
                status = "Загрузка";
                try {
                    download(temp);
                    // cancel() использует ту же блокировку.
                    synchronized (this) {
                        if (!cancelled) {
                            Files.move(temp, target);
                            success = true;
                            finished = true;
                            status = "Готово";
                        }
                    }
                    return;
                } catch (SocketTimeoutException | SocketException | HttpRetryException | EOFException e) {
                    if (i == MAX_ATTEMPTS) {
                        throw e;
                    }
                    status = "Повтор через " + i + " с (" + e.getMessage() + ")";
                    Thread.sleep(i * 1000L);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            status = "Ошибка: " + e.getMessage();
        } finally {
            synchronized (this) {
                finished = true;
            }
            if (temp != null && !success) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException e) {
                    System.err.println("Не удалось удалить " + temp);
                }
            }
        }
    }

    private void download(Path temp) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        try {
            int code = connection.getResponseCode();
            if (code == 408 || code == 429 || code >= 500) {
                throw new HttpRetryException("HTTP " + code, code);
            }
            if (code < 200 || code >= 300 || code == 206) {
                throw new IOException("HTTP " + code);
            }
            size = connection.getContentLengthLong();
            try (InputStream input = connection.getInputStream();
                 OutputStream output = Files.newOutputStream(temp)) {
                byte[] buffer = new byte[16384];
                while (!cancelled) {
                    int count;
                    try {
                        count = input.read(buffer);
                    } catch (IOException e) {
                        throw new HttpRetryException("Ошибка чтения: " + e.getMessage(), code);
                    }
                    if (count == -1) {
                        break;
                    }
                    output.write(buffer, 0, count);
                    received += count;
                }
            }
            if (!cancelled && size >= 0 && received != size) {
                throw new EOFException("Файл получен не полностью");
            }
        } finally {
            connection.disconnect();
        }
    }
}
