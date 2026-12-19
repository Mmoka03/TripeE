package com.tripee.backend.repository.admin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface SourceRepository {
  default Source create(String url, String title, String publisher) {
    return create(url, title, publisher, "UNKNOWN", "UNKNOWN", null);
  }
  Source create(String url, String title, String publisher, String publisherType, String channel, Instant sourcePublishedAt);
  Optional<Source> find(long id);
  List<Source> list(Long before, String query, int fetchLimit);
  record Source(String id, String url, String title, String publisher, Instant createdAt,
                String publisherType, String channel, Instant sourcePublishedAt) {
    public Source(String id, String url, String title, String publisher, Instant createdAt) {
      this(id, url, title, publisher, createdAt, "UNKNOWN", "UNKNOWN", null);
    }
  }
}
