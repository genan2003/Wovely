package com.wovely.notifications.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;

import com.wovely.notifications.config.NotificationProperties;

import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

/** PLAN.md 8.3 — template snapshots: a text and an HTML part, in the reader's language, links made absolute. */
class EmailSenderTest {

    final JavaMailSender mail = mock(JavaMailSender.class);
    EmailSender sender;
    final MessageTexts texts = new MessageTexts();

    @BeforeEach
    void setUp() {
        when(mail.createMimeMessage()).thenAnswer(inv -> new MimeMessage((Session) null));
        sender = new EmailSender(mail, MailTemplates.engine(),
                new NotificationProperties("http://localhost:4200", "Wovely <no-reply@wovely.local>", null, null, null));
    }

    private MimeMessage sent() {
        ArgumentCaptor<MimeMessage> c = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(c.capture());
        return c.getValue();
    }

    private static String part(MimeMessage m, String type) throws Exception {
        Multipart outer = (Multipart) m.getContent();
        return find(outer, type);
    }

    private static String find(Multipart mp, String type) throws Exception {
        for (int i = 0; i < mp.getCount(); i++) {
            BodyPart p = mp.getBodyPart(i);
            if (p.getContent() instanceof Multipart nested) {
                String found = find(nested, type);
                if (found != null) {
                    return found;
                }
            } else if (p.isMimeType(type)) {
                return (String) p.getContent();
            }
        }
        return null;
    }

    @Test
    void romanianNoticeHasATextAndAnHtmlPartWithAnAbsoluteLink() throws Exception {
        sender.send("ana@wovely.test", "Ana", "ro", texts.render("order.shipped.buyer", List.of("ORD-1"), "ro"),
                "/cart?tab=shipped");

        MimeMessage m = sent();
        m.saveChanges();
        assertThat(m.getSubject()).isEqualTo("Comanda ORD-1 a fost expediată");
        assertThat(m.getAllRecipients()[0].toString()).contains("ana@wovely.test");
        assertThat(m.getFrom()[0].toString()).contains("no-reply@wovely.local");
        String text = part(m, "text/plain");
        String html = part(m, "text/html");
        assertThat(text).contains("Bună, Ana").contains("http://localhost:4200/cart?tab=shipped")
                .contains("http://localhost:4200/settings#notifications");
        assertThat(html).contains("lang=\"ro\"").contains("href=\"http://localhost:4200/cart?tab=shipped\"")
                .contains("Comanda ORD-1 a fost expediată");
    }

    @Test
    void englishReadersGetEnglishChrome() throws Exception {
        sender.send("ana@wovely.test", null, "en", texts.render("listing.approved", List.of("Wool scarf", ""), "en"),
                "/seller/inventory");

        MimeMessage m = sent();
        m.saveChanges();
        assertThat(m.getSubject()).contains("Wool scarf");
        assertThat(part(m, "text/plain")).contains("Hello").contains("notification settings");
        assertThat(part(m, "text/html")).contains("lang=\"en\"");
    }

    @Test
    void userTextIsEscapedInHtml() throws Exception {
        sender.send("ana@wovely.test", "<b>Ana</b>", "en",
                texts.render("listing.rejected", List.of("<script>x</script>", "spam"), "en"), "/seller/inventory");

        MimeMessage m = sent();
        m.saveChanges();
        String html = part(m, "text/html");
        assertThat(html).doesNotContain("<script>").contains("&lt;script&gt;").doesNotContain("<b>Ana</b>");
    }

    @Test
    void digestListsTheMessagesAndHowManyThereAre() throws Exception {
        sender.sendDigest("ana@wovely.test", "Ana", "en", List.of(
                texts.render("chat.message", List.of("ion", "Is it handmade?"), "en"),
                texts.render("chat.message", List.of("maria", "Thanks!"), "en")), 2);

        MimeMessage m = sent();
        m.saveChanges();
        assertThat(m.getSubject()).contains("2");
        assertThat(part(m, "text/plain")).contains("Is it handmade?").contains("Thanks!")
                .contains("http://localhost:4200/messages");
        assertThat(part(m, "text/html")).contains("Is it handmade?");
    }

    @Test
    void lineBreaksInUserTextNeverReachTheSubjectHeader() throws Exception {
        sender.send("ana@wovely.test", "Ana", "en",
                texts.render("listing.approved", List.of("Scarf\r\nBcc: victim@example.com", ""), "en"), "/seller/inventory");

        MimeMessage m = sent();
        m.saveChanges();
        assertThat(m.getSubject()).doesNotContain("\r").doesNotContain("\n");
        assertThat(m.getHeader("Bcc")).isNull();
    }

    @Test
    void accountEmailsExplainThemselvesAndDoNotPointToNotificationSettings() throws Exception {
        sender.sendAccount("ana@wovely.test", "Ana", "en", texts.render("account.reset_password", java.util.List.of(), "en"),
                "/reset-password?token=abc", "account.reset_password.cta");

        MimeMessage m = sent();
        m.saveChanges();
        assertThat(m.getSubject()).isEqualTo("Choose a new password");
        String text = part(m, "text/plain");
        assertThat(text).contains("http://localhost:4200/reset-password?token=abc").contains("Choose a new password")
                .contains("ignore this email").doesNotContain("settings#notifications");
        assertThat(part(m, "text/html")).contains("href=\"http://localhost:4200/reset-password?token=abc\"")
                .doesNotContain("settings#notifications");
    }
}
