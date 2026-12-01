package edu.team.harbor.email.maintenance.service;

import edu.team.harbor.email.notification.repository.EmailNotificationRepository;
import edu.team.harbor.email.messaging.repository.*;
import edu.team.harbor.email.maintenance.repository.EmailMaintenanceActionRepository;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class EmailDiagnosticsService {
    private final EmailNotificationRepository notifications;
    private final OutboxMessageRepository outbox;
    private final MessageFailureRepository failures;
    private final EmailMaintenanceActionRepository audits;
    public EmailDiagnosticsService(EmailNotificationRepository notifications, OutboxMessageRepository outbox,
            MessageFailureRepository failures, EmailMaintenanceActionRepository audits) {
        this.notifications = notifications; this.outbox = outbox; this.failures = failures; this.audits = audits;
    }
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> inspect() {
        var page = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdAt"));
        return Map.of("notifications", notifications.findAll(page).map(n -> Map.of(
                "id", n.getId(), "notificationId", n.getNotificationId(), "version", n.getVersion(),
                "state", n.getState(), "attempts", n.getAttempts())).getContent(),
                "outbox", outbox.findAll(page).map(n -> Map.of("id", n.getId(), "messageId", n.getMessageId(),
                "version", n.getVersion(), "state", n.getState(), "attempts", n.getAttempts())).getContent(),
                "failures", failures.findAll(page).map(n -> Map.of("id", n.getId(), "version", n.getVersion(),
                "state", n.getState(), "reasonCode", n.getLastErrorCode())).getContent(),
                "recentActions", audits.findAll(page).map(n -> Map.of("id", n.getId(), "resourceId", n.getResourceId(),
                "action", n.getAction(), "actor", n.getActor(), "createdAt", n.getCreatedAt())).getContent());
    }
}
