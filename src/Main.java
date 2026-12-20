import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class Main {
    private static final Path DIRECTORY = Paths.get("downloads");
    private static final Path REPORT = Paths.get("report.txt");
    private final List<Download> tasks = new ArrayList<>();
    private final List<String> invalid = new ArrayList<>();

    public static void main(String[] args) throws InterruptedException {
        try {
            Path input = Paths.get(args.length > 0 ? args[0] : "urls.txt");
            int limit = args.length > 1 ? Integer.parseInt(args[1]) : 3;
            if (limit < 1 || args.length > 2) {
                throw new IllegalArgumentException();
            }
            if (Files.exists(REPORT) && Files.isSameFile(input, REPORT)) {
                System.err.println("Выберите другой список. report.txt занят отчётом.");
                return;
            }
            Main app = new Main();
            app.readUrls(input);
            if (!app.tasks.isEmpty()) {
                Files.createDirectories(DIRECTORY);
                app.start(limit);
            }
            app.writeReport();
        } catch (IllegalArgumentException e) {
            System.err.println("Запуск: java -cp out Main urls.txt 3 (лимит от 1)");
        } catch (IOException e) {
            System.err.println("Ошибка работы с файлом: " + e.getMessage());
        }
    }

    private void readUrls(Path input) throws IOException {
        Set<Path> names = new HashSet<>();
        for (String line : Files.readAllLines(input, StandardCharsets.UTF_8)) {
            String address = line.replace("\uFEFF", "").trim();
            if (address.isEmpty() || address.startsWith("#")) {
                continue;
            }
            try {
                URI uri = new URI(address);
                if (uri.getHost() == null || uri.getPort() > 65535 ||
                        !("http".equalsIgnoreCase(uri.getScheme()) ||
                          "https".equalsIgnoreCase(uri.getScheme()))) {
                    invalid.add(address);
                    continue;
                }
                URL url = uri.toURL();
                String path = uri.getPath();
                String name = path.substring(path.lastIndexOf('/') + 1)
                        .replaceAll("[^\\p{L}\\p{N}._-]", "_");
                if (name.isEmpty() || name.equals(".") || name.equals("..")) {
                    name = "index.html";
                }
                Path target = DIRECTORY.resolve(name);
                int number = 2;
                while (Files.exists(target) || !names.add(target)) {
                    target = DIRECTORY.resolve(number++ + "_" + name);
                }
                tasks.add(new Download(url, target));
            } catch (URISyntaxException | java.net.MalformedURLException e) {
                invalid.add(address);
            }
        }
    }

    private void start(int limit) throws InterruptedException {
        System.out.println("Для отмены введите номер загрузки и нажмите Enter.");
        showProgress();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(limit, tasks.size()));
        for (Download task : tasks) {
            task.setFuture(pool.submit(task));
        }
        pool.shutdown();

        Thread console = new Thread(this::readCommands);
        console.setDaemon(true);
        console.start();
        while (!pool.awaitTermination(1, TimeUnit.SECONDS)) {
            showProgress();
        }
    }

    private void readCommands() {
        Scanner scanner = new Scanner(System.in);
        while (scanner.hasNextLine()) {
            try {
                int id = Integer.parseInt(scanner.nextLine().trim());
                if (id >= 1 && id <= tasks.size()) {
                    System.out.println(tasks.get(id - 1).cancel()
                            ? "Отменено: " + id : "Загрузка уже завершена или отменена");
                    continue;
                }
            } catch (NumberFormatException e) {
                // Обе ошибки ввода обрабатываются ниже.
            }
            System.out.println("Введите номер от 1 до " + tasks.size());
        }
    }

    private void showProgress() {
        for (int i = 0; i < tasks.size(); i++) {
            System.out.println((i + 1) + ". " + tasks.get(i).progress());
        }
    }

    private void writeReport() throws IOException {
        List<String> lines = new ArrayList<>();
        int done = 0;
        int cancelled = 0;
        for (Download task : tasks) {
            if (task.isSuccess()) {
                done++;
            } else if (task.isCancelled()) {
                cancelled++;
            }
            lines.add((lines.size() + 1) + ". " + task.reportLine());
        }
        for (String address : invalid) {
            lines.add("Некорректный URL: " + address);
        }
        lines.add("Скачано: " + done + ", отменено: " + cancelled
                + ", ошибок: " + (tasks.size() - done - cancelled)
                + ", неверных ссылок: " + invalid.size());
        lines.forEach(System.out::println);
        Files.write(REPORT, lines, StandardCharsets.UTF_8);
        System.out.println("Отчёт сохранён в " + REPORT);
    }
}
