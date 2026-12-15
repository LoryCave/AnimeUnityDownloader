package com.deepcave.audw;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import com.deepcave.audw.models.Episode;
import com.deepcave.audw.models.Record;
import com.deepcave.audw.models.SearchData;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public class Scraper {
    private static final ObjectMapper mapper = new ObjectMapper();
    private File downloadDir = null;
    private boolean dividedFolders = true;

    public void setDownloadDir(File dir) {
        this.downloadDir = dir;
    }

    public void setDivided(boolean divided) {
        this.dividedFolders = divided;
    }

    private String getBaseUrl() {
        return AppSettings.getDownloadUrl().replaceFirst("/+$", "");
    }

    public interface DownloadCallback {
        void onEpisodeStart(int current, int total, String filename);
        void onProgress(long downloaded, long totalBytes);
        void onEpisodeComplete(String filename);
    }

    public List<Record> searchAnime(String key) {
        String baseurl = getBaseUrl() + "/archive?query=";

        try {
            Connection req = Jsoup.connect(baseurl+ key);
            Document doc = req.get();

            Elements elements = doc.select("div[id*=app]");
            String records = elements.getFirst().attr("data-page");

            JsonNode animes = mapper.readTree(records).path("props").path("animes");
            SearchData searchData = mapper.treeToValue(animes, SearchData.class);

            return searchData.getData();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public List<Episode> getEpisodes(String anime) {
        String baseurl = getBaseUrl() + "/anime/" + anime;

        try {
            Connection req = Jsoup.connect(baseurl);
            Document doc = req.get();

            return extractEpisodes(doc, getBaseUrl());
        } catch(IOException e) {
            throw new RuntimeException(e);
        }
    }

    static List<Episode> extractEpisodes(Document doc, String baseUrl) throws IOException {
        Element app = doc.selectFirst("#app[data-page]");
        if (app == null) {
            throw new IOException("Dati della pagina anime non trovati");
        }

        JsonNode pageData = mapper.readTree(app.attr("data-page"));
        if (pageData == null) {
            throw new IOException("Dati della pagina anime non validi");
        }
        JsonNode props = pageData.path("props");
        JsonNode loadedEpisodes = props.path("loadedEpisodes");
        JsonNode episodes = loadedEpisodes.path("episodes");
        JsonNode total = loadedEpisodes.path("total");
        if (!episodes.isArray() || !total.isIntegralNumber() || !total.canConvertToInt()
                || total.intValue() < 0) {
            throw new IOException("Elenco episodi non valido nella pagina anime");
        }
        List<Episode> result = new ArrayList<>();
        if (episodes.size() == total.intValue()) {
            return mapper.readValue(episodes.traverse(mapper), new TypeReference<List<Episode>>() { });
        }

        JsonNode animeId = props.path("anime").path("id");
        JsonNode offset = loadedEpisodes.path("offset");
        JsonNode tabSize = loadedEpisodes.path("tab_size");
        if (!animeId.isIntegralNumber() || !animeId.canConvertToInt() || animeId.intValue() <= 0
                || !offset.isIntegralNumber() || !offset.canConvertToInt() || offset.intValue() < 0
                || !tabSize.isIntegralNumber() || !tabSize.canConvertToInt() || tabSize.intValue() <= 0) {
            throw new IOException("Metadati di paginazione degli episodi non validi");
        }

        int start = offset.intValue();
        while (result.size() < total.intValue()) {
            String response = Jsoup.connect(baseUrl + "/api/anime/" + animeId.intValue() + "/episodes")
                    .data("start", Integer.toString(start))
                    .ignoreContentType(true)
                    .execute().body();
            JsonNode page = mapper.readTree(response);
            if (page == null) {
                throw new IOException("Risposta vuota durante il recupero degli episodi");
            }
            JsonNode pageEpisodes = page.path("episodes");
            if (!pageEpisodes.isArray() || pageEpisodes.isEmpty()
                    || !page.path("start").isIntegralNumber() || page.path("start").asLong() != start
                    || !page.path("total").isIntegralNumber() || page.path("total").asLong() != total.intValue()) {
                throw new IOException("Risposta non valida durante il recupero degli episodi");
            }
            result.addAll(mapper.readValue(pageEpisodes.traverse(mapper), new TypeReference<List<Episode>>() { }));
            if (result.size() > total.intValue() || start > Integer.MAX_VALUE - tabSize.intValue()) {
                throw new IOException("Paginazione degli episodi non valida");
            }
            start += tabSize.intValue();
        }
        return result;
    }

    public void downloadAllAnime(String anime, DownloadCallback callback, BooleanSupplier isCancelled) {
        List<Episode> episodes = getEpisodes(anime);
        downloadAnime(anime, episodes, callback, isCancelled);
    }

    @SuppressWarnings("deprecation")
    public void downloadAnime(String anime, List<Episode> episodes, DownloadCallback callback, BooleanSupplier isCancelled) {
        String baseurl = getBaseUrl() + "/anime/" + anime;

        File baseDir = downloadDir != null ? downloadDir : new File(".");
        File animeFolder = dividedFolders ? new File(baseDir, anime) : baseDir;
        animeFolder.mkdirs();

        try {
            int total = episodes.size();

            for (int i = 0; i < total; i++) {
                if (isCancelled.getAsBoolean()) break;
                Episode episode = episodes.get(i);

                Integer videoId = null;
                String videoLanguage = null;
                if (episode.getVideos() != null) {
                    Episode.Video video = episode.getVideos().stream()
                            .filter(v -> v != null && v.getId() != null)
                            .findFirst()
                            .orElse(null);
                    if (video != null) {
                        videoId = video.getId();
                        videoLanguage = video.getLanguage();
                    }
                }
                if (videoId == null) {
                    System.err.println("Video ID not found for episode " + (i + 1));
                    continue;
                }

                Document ep_doc = Jsoup.connect(baseurl + "/" + videoId).get();
                Element app = ep_doc.selectFirst("#app[data-page]");
                if (app != null) {
                    JsonNode pageData = mapper.readTree(app.attr("data-page"));
                    JsonNode video = pageData.path("props").path("video");
                    if (video.path("id").isIntegralNumber()) {
                        videoId = video.path("id").intValue();
                        videoLanguage = video.path("language").asText(null);
                    }
                }

                if (episode.getId() == null || episode.getId() <= 0) {
                    throw new IOException("ID episodio non valido per l'episodio " + episode.getNumber());
                }
                String dw_url = resolveDownloadUrl(getBaseUrl(), episode.getId(), videoLanguage);
                if (dw_url == null) {
                    System.err.println("Download URL not found for episode " + (i + 1));
                    continue;
                }

                String filename = getFilename(dw_url);
                if (filename == null) filename = "episode_" + (i + 1) + ".mp4";

                File outputFile = new File(animeFolder, filename);
                if (outputFile.exists()) {
                    if (callback != null) callback.onEpisodeComplete(filename);
                    continue;
                }

                if (callback != null) callback.onEpisodeStart(i + 1, total, filename);

                HttpURLConnection connection = (HttpURLConnection) new URL(dw_url).openConnection();
                connection.connect();
                long totalBytes = connection.getContentLengthLong();

                boolean episodeCancelled = false;
                try (InputStream in = connection.getInputStream();
                    FileOutputStream fos = new FileOutputStream(outputFile)) {
                    byte[] buffer = new byte[8192];
                    long dl = 0;
                    int read;
                    int lastPct = -1;
                    
                    while ((read = in.read(buffer)) != -1) {
                        if (isCancelled.getAsBoolean()) {
                            episodeCancelled = true;
                            break;
                        }

                        fos.write(buffer, 0, read);
                        dl += read;
                        if (callback != null) {
                            int pct = totalBytes > 0 ? (int) (dl * 100 / totalBytes) : -1;
                            if (pct != lastPct) {
                                lastPct = pct;
                                callback.onProgress(dl, totalBytes);
                            }
                        }
                    }
                }

                if (episodeCancelled) {
                    outputFile.delete();
                    break;
                }

                if (callback != null)
                    callback.onEpisodeComplete(filename);
            }
        } catch (IOException e) {
            if (!isCancelled.getAsBoolean()) {
                throw new RuntimeException(e);
            }
        }
    }

    static String resolveDownloadUrl(String baseUrl, int episodeId, String language) throws IOException {
        String response = Jsoup.connect(baseUrl + "/api/episodes/" + episodeId + "/downloads")
                .ignoreContentType(true)
                .execute()
                .body();
        JsonNode downloads = mapper.readTree(response);
        if (downloads == null || !downloads.isArray() || downloads.isEmpty()) {
            return null;
        }

        JsonNode download = null;
        if (language != null) {
            for (JsonNode item : downloads) {
                if (language.equalsIgnoreCase(item.path("language").asText())) {
                    download = item;
                    break;
                }
            }
        }
        if (download == null) download = downloads.get(0);

        JsonNode videoId = download.path("id");
        if (!videoId.isIntegralNumber() || !videoId.canConvertToInt() || videoId.intValue() <= 0) {
            throw new IOException("ID video non valido nei download dell'episodio " + episodeId);
        }
        JsonNode renditions = download.path("renditions");
        if (!renditions.isArray() || renditions.isEmpty()) {
            return null;
        }
        int quality = -1;
        for (JsonNode rendition : renditions) {
            if (rendition.path("quality").isIntegralNumber()) {
                quality = Math.max(quality, rendition.path("quality").intValue());
            }
        }
        if (quality <= 0) return null;

        URL route = new URL(baseUrl + "/episode-videos/" + videoId.intValue() + "/download?quality=" + quality);
        HttpURLConnection connection = (HttpURLConnection) route.openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            int status = connection.getResponseCode();
            if (status < 300 || status >= 400) return null;

            String location = connection.getHeaderField("Location");
            if (location == null || location.isBlank()) return null;
            return location.startsWith("http") ? location : new URL(route, location).toString();
        } finally {
            connection.disconnect();
        }
    }

    static String getFilename(String downloadUrl) {
        int queryIndex = downloadUrl.indexOf('?');
        if (queryIndex < 0) return null;
        for (String parameter : downloadUrl.substring(queryIndex + 1).split("&")) {
            int separator = parameter.indexOf('=');
            if (separator > 0 && "filename".equals(parameter.substring(0, separator))) {
                return URLDecoder.decode(parameter.substring(separator + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
