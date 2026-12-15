package com.deepcave.audw;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;

import com.deepcave.audw.models.Episode;

class ScraperTest {
    @Test
    void resolvesDownloadsByEpisodeIdAndSelectedVideoLanguage() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestedRoute = new AtomicReference<>();
        server.createContext("/api/episodes/89280/downloads", exchange -> {
            byte[] body = ("[{\"id\":110382,\"language\":\"jpn\",\"renditions\":[{\"quality\":720}]},"
                    + "{\"id\":110798,\"language\":\"ita\",\"renditions\":["
                    + "{\"quality\":480},{\"quality\":1080},{\"quality\":720}]}]")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/episode-videos/", exchange -> {
            requestedRoute.set(exchange.getRequestURI().toString());
            exchange.getResponseHeaders().add("Location", "/media/episode.mp4?filename=episode.mp4");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            assertEquals(baseUrl + "/media/episode.mp4?filename=episode.mp4",
                    Scraper.resolveDownloadUrl(baseUrl, 89280, "ITA"));
            assertEquals("/episode-videos/110798/download?quality=1080", requestedRoute.get());

            assertEquals(baseUrl + "/media/episode.mp4?filename=episode.mp4",
                    Scraper.resolveDownloadUrl(baseUrl, 89280, null));
            assertEquals("/episode-videos/110382/download?quality=720", requestedRoute.get());

            Scraper.resolveDownloadUrl(baseUrl, 89280, "eng");
            assertEquals("/episode-videos/110382/download?quality=720", requestedRoute.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsDownloadMetadataWithoutVideoId() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/episodes/89280/downloads", exchange -> {
            byte[] body = "[{\"language\":\"ita\",\"renditions\":[{\"quality\":1080}]}]"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            IOException error = assertThrows(IOException.class,
                    () -> Scraper.resolveDownloadUrl(baseUrl, 89280, "ita"));
            assertTrue(error.getMessage().contains("ID video"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void extractsEpisodesFromEncodedPageData() throws IOException {
        StringBuilder json = new StringBuilder("{\"props\":{\"loadedEpisodes\":{\"episodes\":[");
        for (int i = 0; i < 12; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"id\":").append(45547 + i)
                    .append(",\"number\":\"").append(i + 1)
                    .append("\",\"videos\":[{\"id\":52533}]}");
        }
        json.append("],\"total\":12}}}");
        Document doc = Jsoup.parse("<div id=\"app\"></div>");
        doc.selectFirst("#app").attr("data-page", json.toString());
        doc = Jsoup.parse(doc.outerHtml());

        List<Episode> episodes = Scraper.extractEpisodes(doc, "http://localhost");

        assertEquals(12, episodes.size());
        assertEquals(45547, episodes.getFirst().getId());
        assertEquals("1", episodes.getFirst().getNumber());
        assertEquals(45558, episodes.getLast().getId());
        assertEquals("12", episodes.getLast().getNumber());
        assertEquals(52533, episodes.getFirst().getVideos().getFirst().getId());
    }

    @Test
    void decodesFilenameFromDownloadUrl() {
        assertEquals("FunewoAmu_Ep_09_SUB_ITA.mp4",
                Scraper.getFilename("https://cdn.example/download.mp4?token=x&filename=FunewoAmu_Ep_09_SUB_ITA.mp4"));
    }

    @Test
    void rejectsMissingOrInvalidPagination() {
        assertThrows(IOException.class, () -> Scraper.extractEpisodes(
                Jsoup.parse("<div id=\"app\"></div>"), "http://localhost"));
        assertThrows(IOException.class, () -> Scraper.extractEpisodes(
                Jsoup.parse("<div id=\"app\" data-page=\"\"></div>"), "http://localhost"));

        Document doc = Jsoup.parse("<div id=\"app\"></div>");
        doc.selectFirst("#app").attr("data-page",
                "{\"props\":{\"loadedEpisodes\":{\"episodes\":[],\"total\":1}}}");
        IOException error = assertThrows(IOException.class, () -> Scraper.extractEpisodes(doc, "http://localhost"));
        assertTrue(error.getMessage().contains("paginazione"));
    }

    @Test
    void retrievesAllPagesWhenInitialEpisodesAreIncomplete() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/anime/3126/episodes", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            String json = "start=1".equals(query)
                    ? "{\"episodes\":[{\"id\":45547,\"number\":\"1\"}],\"start\":1,\"total\":2}"
                    : "{\"episodes\":[{\"id\":45548,\"number\":\"2\"}],\"start\":2,\"total\":2}";
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            Document doc = Jsoup.parse("<div id=\"app\"></div>");
            doc.selectFirst("#app").attr("data-page",
                    "{\"props\":{\"anime\":{\"id\":3126},\"loadedEpisodes\":"
                            + "{\"episodes\":[{\"id\":45547,\"number\":\"1\"}],"
                            + "\"start\":1,\"offset\":1,\"tab_size\":1,\"total\":2}}}");
            List<Episode> episodes = Scraper.extractEpisodes(doc, "http://127.0.0.1:" + server.getAddress().getPort());
            assertEquals(2, episodes.size());
            assertEquals(45547, episodes.getFirst().getId());
            assertEquals(45548, episodes.getLast().getId());
        } finally {
            server.stop(0);
        }
    }
}
