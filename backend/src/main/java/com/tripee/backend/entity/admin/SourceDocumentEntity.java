package com.tripee.backend.entity.admin;

import jakarta.persistence.*;
import java.time.Instant;

/** 출처의 발행 정보와 DB에서 부여하는 문서 등록 시각을 구분해 매핑함. */
@Entity
@Table(name = "source_document")
public class SourceDocumentEntity {
  @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
  private String url;
  private String title;
  private String publisher;
  @Column(name = "publisher_type") private String publisherType;
  private String channel;
  @Column(name = "source_published_at") private Instant sourcePublishedAt;
  @Column(name = "created_at", insertable = false, updatable = false) private Instant createdAt;
  protected SourceDocumentEntity() {}
  public SourceDocumentEntity(String url, String title, String publisher) {
    this(url, title, publisher, "UNKNOWN", "UNKNOWN", null);
  }
  public SourceDocumentEntity(String url, String title, String publisher, String publisherType,
                              String channel, Instant sourcePublishedAt) {
    this.url = url;
    this.title = title;
    this.publisher = publisher;
    this.publisherType = publisherType;
    this.channel = channel;
    this.sourcePublishedAt = sourcePublishedAt;
  }
  public Long id() { return id; }
  public String url() { return url; }
  public String title() { return title; }
  public String publisher() { return publisher; }
  public Instant createdAt() { return createdAt; }
  public String publisherType() { return publisherType; }
  public String channel() { return channel; }
  public Instant sourcePublishedAt() { return sourcePublishedAt; }
}
