package io.github.airajena.nirnay.payouts.files;

import io.github.airajena.nirnay.payouts.files.BankFileStore.FileId;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/** Downloads files from the banks. */
@Component
class FileClient {

    private static final Duration LONGEST_DOWNLOAD = Duration.ofMinutes(5);

    private final FileSettings settings;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    FileClient(FileSettings settings) {
        this.settings = settings;
    }

    /**
     * Downloads a file. The answer may be cut off, which only the {@link BankFileReader} can notice.
     *
     * @return false if the bank does not offer the file yet
     */
    boolean download(FileId file, Path target) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(settings.bankUrl() + "/" + file.bankCode() + "/files/" + file.date()))
                .header("Authorization", "Bearer " + settings.key())
                .build();
        CompletableFuture<HttpResponse<Path>> call =
                http.sendAsync(request, BodyHandlers.limiting(BodyHandlers.ofFile(target), settings.longestFile()));
        try {
            int code = call.get(LONGEST_DOWNLOAD.toSeconds(), TimeUnit.SECONDS).statusCode();
            if (code != 200 && code != 404) {
                throw new IOException("HTTP " + code);
            }
            return code == 200;
        } catch (ExecutionException e) {
            throw new IOException(e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("the download takes too long", e);
        } finally {
            call.cancel(true);
        }
    }
}
