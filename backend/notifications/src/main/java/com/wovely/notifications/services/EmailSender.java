package com.wovely.notifications.services;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import com.wovely.notifications.config.NotificationProperties;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

/**
 * Builds and sends emails (PLAN.md 8.3): a plain-text and an HTML alternative from {@code templates/mail}, in the
 * reader's language. Links are made absolute with {@code notifications.public-url}; every email links to the
 * notification settings.
 */
@Component
public class EmailSender {

    private final JavaMailSender mail;
    private final TemplateEngine templates;
    private final NotificationProperties props;
    private final MessageTexts texts = new MessageTexts();

    public EmailSender(JavaMailSender mail, TemplateEngine mailTemplateEngine, NotificationProperties props) {
        this.mail = mail;
        this.templates = mailTemplateEngine;
        this.props = props;
    }

    public void send(String to, String name, String language, MessageTexts.Rendered text, String link) {
        Map<String, Object> vars = common(name, language);
        vars.put("title", text.title());
        vars.put("body", text.body());
        vars.put("link", absolute(link));
        vars.put("cta", texts.text("mail.cta", language));
        deliver(to, text.title(), "notification", vars);
    }

    /**
     * An account email (PLAN.md 9.1): the user asked for it, so the footer says how to ignore it instead of pointing at
     * notification settings.
     */
    public void sendAccount(String to, String name, String language, MessageTexts.Rendered text, String link,
            String ctaKey) {
        Map<String, Object> vars = common(name, language);
        vars.put("title", text.title());
        vars.put("body", text.body());
        vars.put("link", absolute(link));
        vars.put("cta", texts.text(ctaKey, language));
        vars.put("footer", texts.text("mail.footer.account", language));
        vars.remove("settingsLink");
        deliver(to, text.title(), "notification", vars);
    }

    /** One email for unread chat: up to 10 messages shown, {@code total} counted. */
    public void sendDigest(String to, String name, String language, List<MessageTexts.Rendered> messages, int total) {
        Map<String, Object> vars = common(name, language);
        String subject = texts.text("mail.digest.subject", language, total);
        vars.put("title", subject);
        vars.put("intro", texts.text("mail.digest.intro", language, total));
        vars.put("messages", messages.stream().limit(10).toList());
        vars.put("link", absolute("/messages"));
        vars.put("cta", texts.text("mail.digest.cta", language));
        deliver(to, subject, "digest", vars);
    }

    private Map<String, Object> common(String name, String language) {
        Map<String, Object> vars = new java.util.HashMap<>();
        vars.put("lang", MessageTexts.locale(language).getLanguage());
        vars.put("greeting", name == null || name.isBlank() ? texts.text("mail.greeting.anonymous", language)
                : texts.text("mail.greeting", language, name));
        vars.put("settingsLink", absolute("/settings#notifications"));
        vars.put("footer", texts.text("mail.footer", language));
        vars.put("settingsLabel", texts.text("mail.settings", language));
        return vars;
    }

    private void deliver(String to, String subject, String template, Map<String, Object> vars) {
        Context ctx = new Context(MessageTexts.locale((String) vars.get("lang")), vars);
        String text = templates.process(template + ".txt", ctx);
        String html = templates.process(template + ".html", ctx);
        try {
            MimeMessage message = mail.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(props.mailFrom());
            helper.setTo(to);
            helper.setSubject(oneLine(subject)); // titles contain user text (listing names): no header injection
            helper.setText(text, html);
            mail.send(message);
        } catch (MessagingException e) {
            throw new MailSendException("Could not build the email to " + to, e);
        }
    }

    /** Line breaks and other control characters collapsed to single spaces. */
    static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("[\\p{Cntrl}\\u2028\\u2029]+", " ").strip();
    }

    private String absolute(String path) {
        return props.publicUrl() + (path == null || path.isBlank() ? "/" : path.startsWith("/") ? path : "/" + path);
    }
}
