package org.schabi.newpipe.util;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.comments.CommentsInfo;
import org.schabi.newpipe.extractor.comments.CommentsInfoItem;
import org.schabi.newpipe.extractor.stream.Description;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cargador de comentarios propio (Vybra) como respaldo del extractor.
 *
 * El extractor marca "comentarios deshabilitados" cuando no encuentra el
 * token de la sección de comentarios en la respuesta de YouTube, algo que
 * hoy pasa en todos los videos. Este respaldo pide los comentarios directo
 * a la API interna de YouTube (youtubei/v1/next, cliente WEB) y parsea las
 * entidades actuales (commentEntityPayload).
 */
public final class VybraCommentsFallback {

    public static final String PAGE_PREFIX = "vybra-comments:";

    private static final String API_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8";
    private static final Pattern VIDEO_ID = Pattern.compile(
            "(?:v=|youtu\\.be/|shorts/|live/)([A-Za-z0-9_-]{11})");

    private VybraCommentsFallback() {
    }

    public static boolean isYoutubeUrl(final String url) {
        return url != null && (url.contains("youtube.com") || url.contains("youtu.be"));
    }

    /**
     * Si el extractor devolvió comentarios deshabilitados o vacíos, intenta
     * cargarlos por Innertube y rellena el mismo CommentsInfo.
     *
     * @return true si se cargaron comentarios
     */
    public static boolean fillIfNeeded(final CommentsInfo info, final String url) {
        if (info == null || !isYoutubeUrl(url)) {
            return false;
        }
        if (!info.isCommentsDisabled() && info.getRelatedItems() != null
                && !info.getRelatedItems().isEmpty()) {
            return false;
        }
        try {
            final String videoId = extractVideoId(url);
            if (videoId == null) {
                return false;
            }
            final JSONObject watch = postNext(new JSONObject().put("videoId", videoId));
            final String token = findCommentsToken(watch);
            if (token == null) {
                return false;
            }
            final PageData page = fetchCommentsPage(info.getServiceId(), url, token);
            if (page.items.isEmpty()) {
                return false;
            }
            info.setCommentsDisabled(false);
            info.setRelatedItems(page.items);
            info.setNextPage(page.nextToken == null ? null
                    : new Page(url, PAGE_PREFIX + page.nextToken));
            return true;
        } catch (final Exception ignored) {
            return false;
        }
    }

    public static ListExtractor.InfoItemsPage<CommentsInfoItem> loadMore(
            final int serviceId, final String url, final Page page) throws Exception {
        final String token = page.getId().substring(PAGE_PREFIX.length());
        final PageData data = fetchCommentsPage(serviceId, url, token);
        final Page next = data.nextToken == null ? null
                : new Page(url, PAGE_PREFIX + data.nextToken);
        return new ListExtractor.InfoItemsPage<>(data.items, next, List.of());
    }

    private static final class PageData {
        private final List<CommentsInfoItem> items;
        private final String nextToken;

        private PageData(final List<CommentsInfoItem> items, final String nextToken) {
            this.items = items;
            this.nextToken = nextToken;
        }
    }

    private static PageData fetchCommentsPage(final int serviceId, final String url,
                                              final String token) throws Exception {
        final JSONObject response = postNext(new JSONObject().put("continuation", token));
        final List<CommentsInfoItem> items = new ArrayList<>();
        collectComments(response, serviceId, url, items);
        return new PageData(items, findNextToken(response));
    }

    private static void collectComments(final Object node, final int serviceId,
                                        final String url,
                                        final List<CommentsInfoItem> out) {
        if (node instanceof JSONObject) {
            final JSONObject obj = (JSONObject) node;
            final JSONObject payload = obj.optJSONObject("commentEntityPayload");
            if (payload != null) {
                final CommentsInfoItem item = parseComment(payload, serviceId, url);
                if (item != null) {
                    out.add(item);
                }
            }
            final JSONArray names = obj.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    collectComments(obj.opt(names.optString(i)), serviceId, url, out);
                }
            }
        } else if (node instanceof JSONArray) {
            final JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                collectComments(arr.opt(i), serviceId, url, out);
            }
        }
    }

    private static CommentsInfoItem parseComment(final JSONObject payload,
                                                 final int serviceId, final String url) {
        final JSONObject properties = payload.optJSONObject("properties");
        final JSONObject author = payload.optJSONObject("author");
        if (properties == null || author == null) {
            return null;
        }
        final String text = properties.optJSONObject("content") == null ? ""
                : properties.optJSONObject("content").optString("content", "");
        if (text.isEmpty()) {
            return null;
        }
        final String name = author.optString("displayName", "");
        final CommentsInfoItem item = new CommentsInfoItem(serviceId, url, name);
        item.setCommentId(properties.optString("commentId", ""));
        item.setCommentText(new Description(text, Description.Type.PLAIN_TEXT));
        item.setUploaderName(name);
        final String channelId = author.optString("channelId", "");
        if (!channelId.isEmpty()) {
            item.setUploaderUrl("https://www.youtube.com/channel/" + channelId);
        }
        final String avatar = author.optString("avatarThumbnailUrl", "");
        if (!avatar.isEmpty()) {
            item.setUploaderAvatars(List.of(
                    new Image(avatar, Image.HEIGHT_UNKNOWN, Image.WIDTH_UNKNOWN,
                            Image.ResolutionLevel.MEDIUM)));
        }
        item.setUploaderVerified(author.optBoolean("isVerified", false));
        item.setTextualUploadDate(properties.optString("publishedTime", ""));
        final JSONObject toolbar = payload.optJSONObject("toolbar");
        if (toolbar != null) {
            item.setTextualLikeCount(toolbar.optString("likeCountNotliked",
                    toolbar.optString("likeCountLiked", "")));
        }
        item.setLikeCount(CommentsInfoItem.NO_LIKE_COUNT);
        item.setReplyCount(CommentsInfoItem.UNKNOWN_REPLY_COUNT);
        return item;
    }

    private static String findCommentsToken(final JSONObject watch) {
        // 1) Sección de comentarios clásica (itemSectionRenderer comments-section)
        final String classic = findInCommentsSection(watch);
        if (classic != null) {
            return classic;
        }
        // 2) Panel de interacción (engagementPanels), layout actual de YouTube
        final JSONArray panels = watch.optJSONArray("engagementPanels");
        if (panels != null) {
            for (int i = 0; i < panels.length(); i++) {
                final JSONObject panel = panels.optJSONObject(i);
                if (panel == null) {
                    continue;
                }
                final String token = findContinuationToken(panel);
                if (token != null) {
                    return token;
                }
            }
        }
        return null;
    }

    private static String findInCommentsSection(final Object node) {
        if (node instanceof JSONObject) {
            final JSONObject obj = (JSONObject) node;
            final JSONObject section = obj.optJSONObject("itemSectionRenderer");
            if (section != null && "comments-section".equals(section.optString("targetId"))) {
                return findContinuationToken(section);
            }
            final JSONArray names = obj.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    final String found = findInCommentsSection(obj.opt(names.optString(i)));
                    if (found != null) {
                        return found;
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            final JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                final String found = findInCommentsSection(arr.opt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static String findContinuationToken(final Object node) {
        if (node instanceof JSONObject) {
            final JSONObject obj = (JSONObject) node;
            final JSONObject command = obj.optJSONObject("continuationCommand");
            if (command != null && !command.optString("token").isEmpty()) {
                return command.optString("token");
            }
            final JSONArray names = obj.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    final String found = findContinuationToken(obj.opt(names.optString(i)));
                    if (found != null) {
                        return found;
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            final JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                final String found = findContinuationToken(arr.opt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static String findNextToken(final JSONObject response) {
        // El token de la página siguiente viene en el último
        // continuationItemRenderer de appendContinuationItemsAction.
        final List<String> tokens = new ArrayList<>();
        collectAppendTokens(response, tokens);
        return tokens.isEmpty() ? null : tokens.get(tokens.size() - 1);
    }

    private static void collectAppendTokens(final Object node, final List<String> out) {
        if (node instanceof JSONObject) {
            final JSONObject obj = (JSONObject) node;
            final JSONObject append = obj.optJSONObject("appendContinuationItemsAction");
            if (append != null) {
                final JSONArray items = append.optJSONArray("continuationItems");
                if (items != null && items.length() > 0) {
                    final String token = findContinuationToken(items.opt(items.length() - 1));
                    if (token != null) {
                        out.add(token);
                    }
                }
            }
            final JSONArray names = obj.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    collectAppendTokens(obj.opt(names.optString(i)), out);
                }
            }
        } else if (node instanceof JSONArray) {
            final JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                collectAppendTokens(arr.opt(i), out);
            }
        }
    }

    private static String extractVideoId(final String url) {
        final Matcher matcher = VIDEO_ID.matcher(url);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static JSONObject postNext(final JSONObject body) throws Exception {
        final JSONObject client = new JSONObject()
                .put("clientName", "WEB")
                .put("clientVersion", "2.20250101.00.00")
                .put("hl", "es")
                .put("gl", "AR");
        body.put("context", new JSONObject().put("client", client));

        final URL endpoint = new URL(
                "https://www.youtube.com/youtubei/v1/next?key=" + API_KEY + "&prettyPrint=false");
        final HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(20000);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                        + " (KHTML, like Gecko) Chrome/131.0 Safari/537.36");
        try (OutputStream out = connection.getOutputStream()) {
            out.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        final StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                connection.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
        }
        return new JSONObject(response.toString());
    }
}
