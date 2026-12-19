package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.jdbc.PhotoRetentionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@Profile("postgres")
public class PhotoRetentionService {
  private final PhotoRetentionRepository repository;
  private final int days;

  public PhotoRetentionService(PhotoRetentionRepository repository,
      @Value("${tripee.photos.evidence-retention-days:0}") int days) {
    this.repository = repository;
    this.days = days;
  }

  @Scheduled(fixedDelayString = "${tripee.photos.retention-delay-ms:3600000}", initialDelay = 60000)
  public void cleanup() {
    repository.unlinked().forEach(repository::removeUnlinked);
    if (days > 0) repository.expired(days).forEach(ref -> repository.removeExpired(ref, days));
  }
}
