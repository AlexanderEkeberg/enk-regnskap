package no.aeregnskap.platform.mail;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import no.aeregnskap.platform.observability.ErrorEvents;

@Component
class SmtpMailer implements Mailer {

    private final ErrorEvents errors;

    private final JavaMailSender sender;
    private final String from;

    SmtpMailer(JavaMailSender sender, @Value("${regnskap.mail.from}") String from, ErrorEvents errors) {
        this.sender = sender;
        this.from = from;
        this.errors = errors;
    }

    @Override
    public void send(String to, String subject, String text) {
        try {
            sendRequired(to, subject, text);
        } catch (MailException e) {
            // Registrert i sendRequired. Skal ikke stoppe det brukeren holder på med.
        }
    }

    @Override
    public void sendRequired(String to, String subject, String text) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);
        try {
            sender.send(message);
        } catch (MailException e) {
            errors.record(ErrorEvents.Source.EMAIL, e);
            throw e;
        }
    }

    @Override
    public void sendWithAttachment(String to, String subject, String text, Attachment attachment) throws Exception {
        jakarta.mail.internet.MimeMessage message = sender.createMimeMessage();
        var helper = new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
        helper.setFrom(from);
        helper.setTo(to);
        helper.setSubject(subject);
        helper.setText(text);
        helper.addAttachment(attachment.filename(),
            new org.springframework.core.io.ByteArrayResource(attachment.content()), attachment.contentType());
        sender.send(message);
    }
}
