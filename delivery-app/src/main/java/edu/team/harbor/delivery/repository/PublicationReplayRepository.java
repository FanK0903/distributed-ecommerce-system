package edu.team.harbor.delivery.repository;

import edu.team.harbor.delivery.model.PublicationReplay;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface PublicationReplayRepository extends JpaRepository<PublicationReplay, UUID> {
}
