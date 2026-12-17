package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.enums.UserRole;

public interface EmailSender {

    void sendPasswordResetEmail(String recipientEmail, String link);

    void sendInvitationEmail(String recipientEmail, String companyName, UserRole role, String invitationLink);
}
