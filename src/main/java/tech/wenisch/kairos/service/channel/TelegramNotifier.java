package tech.wenisch.kairos.service.channel;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.NotificationProviderType;
import tech.wenisch.kairos.service.NotificationHttpClientFactory;

/** Telegram Bot API, sendMessage with HTML formatting. */
@Component
@RequiredArgsConstructor
public class TelegramNotifier implements ChannelNotifier {

    private static final String API = "https://api.telegram.org/bot";
    private static final int MAX_LENGTH = 4096;

    private final NotificationHttpClientFactory httpClientFactory;

    @Override
    public NotificationProviderType type() {
        return NotificationProviderType.TELEGRAM;
    }

    @Override
    public void send(NotificationProvider provider, NotificationMessage message, MonitoredResource resource) {
        String token = provider.getTelegramBotToken();
        String chat = provider.getTelegramChatId();
        if (token == null || token.isBlank() || chat == null || chat.isBlank()) {
            throw new IllegalStateException("Telegram bot token and chat id are required");
        }
        try {
            ChannelHttp.postJson(httpClientFactory.forProvider(provider, resource), API + token.trim() + "/sendMessage",
                    payload(chat.trim(), message), "Telegram");
        } catch (RuntimeException ex) {
            // The token is part of the URL, and client errors quote the URL.
            throw new RuntimeException(ex.getMessage() == null ? "Telegram send failed"
                    : ex.getMessage().replace(token.trim(), "<bot token>"));
        }
    }

    static Map<String, Object> payload(String chatId, NotificationMessage message) {
        StringBuilder text = new StringBuilder();
        text.append(message.emoji()).append(" <b>").append(escape(message.title())).append("</b>");
        if (message.text() != null && !message.text().equals(message.title())) {
            text.append('\n').append(escape(message.text()));
        }
        for (NotificationMessage.Fact fact : message.facts()) {
            text.append("\n<b>").append(escape(fact.name())).append(":</b> ").append(escape(fact.value()));
        }
        String rendered = text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH - 1) + "…" : text.toString();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("chat_id", chatId);
        body.put("text", rendered);
        body.put("parse_mode", "HTML");
        body.put("disable_web_page_preview", true);
        return body;
    }

    static String escape(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
