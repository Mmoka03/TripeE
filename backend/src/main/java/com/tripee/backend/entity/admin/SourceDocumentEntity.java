package com.tripee.backend.entity.admin;

import jakarta.persistence.*;
import java.time.Instant;

/** 출처의 발행 정보와 DB에서 부여하는 문서 등록 시각을 구분해 매핑함. */
@Entity
@Table(name = "source_document")
public class SourceDocumentEntity {
  /** 콘텐츠와 안전 항목이 근거로 참조하는 출처 문서 ID. */
  @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
  /** 등록한 원문 주소. 같은 URL을 가진 문서도 별도 ID로 구분함. */
  private String url;
  /** 관리자가 근거 자료를 검색하고 대조할 때 사용할 문서 제목. */
  private String title;
  /** 원문 발행처 이름으로 확인할 수 없으면 {@code null}. */
  private String publisher;
  /** 공식 경보의 정부 출처 등 근거 적합성을 판단할 발행 주체 분류. */
  @Column(name = "publisher_type") private String publisherType;
  /** 웹사이트·SNS 등 자료를 입수한 경로의 분류. */
  private String channel;
  /** 원문이 실제 발행된 시각으로 알 수 없으면 {@code null}. */
  @Column(name = "source_published_at") private Instant sourcePublishedAt;
  /** DB가 행 생성 시 부여하는 등록 시각으로 JPA 쓰기 대상에서 제외함. */
  @Column(name = "created_at", insertable = false, updatable = false) private Instant createdAt;
  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected SourceDocumentEntity() {}
  /**
   * 발행 주체와 매체의 분류 정보가 없는 기존 입력은 미분류로 등록함.
   *
   * @param url 출처 원문 주소
   * @param title 원문 제목
   * @param publisher 발행처 또는 {@code null}
   */
  public SourceDocumentEntity(String url, String title, String publisher) {
    this(url, title, publisher, "UNKNOWN", "UNKNOWN", null);
  }
  /**
   * 출처를 새 문서로 등록하도록 구성하고 ID와 시스템 등록 시각은 DB에 맡김.
   *
   * @param url 출처의 HTTP 또는 HTTPS 주소
   * @param title 원문 제목
   * @param publisher 문서에 표기된 발행처
   * @param publisherType 발행 기관의 유형. 미분류이면 {@code UNKNOWN}
   * @param channel 자료를 확인한 매체 유형
   * @param sourcePublishedAt 원문에 명시된 발행 시각. 미상이면 {@code null}
   */
  public SourceDocumentEntity(String url, String title, String publisher, String publisherType,
                              String channel, Instant sourcePublishedAt) {
    this.url = url;
    this.title = title;
    this.publisher = publisher;
    this.publisherType = publisherType;
    this.channel = channel;
    this.sourcePublishedAt = sourcePublishedAt;
  }

  /**
   * 콘텐츠와 안전정보에서 같은 원문을 참조할 때 사용함.
   *
   * @return 문서 참조용 ID. 저장 전에는 {@code null} 가능
   */
  public Long id() { return id; }

  /**
   * 발행처가 제공한 원문을 다시 대조할 때 사용함.
   *
   * @return 원문 확인에 사용할 등록 주소
   */
  public String url() { return url; }

  /**
   * 검색 목록에서 연결할 문서를 구별할 수 있도록 함.
   *
   * @return 검색 결과에 표시할 원문 제목
   */
  public String title() { return title; }

  /**
   * 발행 기관의 분류와 별개로 실제 발행처 이름을 읽음.
   *
   * @return 원문 발행처 이름 또는 {@code null}
   */
  public String publisher() { return publisher; }

  /**
   * 시스템에 문서를 등록한 시점을 원문의 발행 시점과 구분함.
   *
   * @return DB에서 조회한 등록 시각. 저장 직후 다시 읽기 전에는 {@code null} 가능
   */
  public Instant createdAt() { return createdAt; }

  /**
   * 안전정보의 근거로 정부·기관 자료가 필요한 경우에 사용함.
   *
   * @return 근거의 신뢰성 검토에 사용하는 발행 주체 분류
   */
  public String publisherType() { return publisherType; }

  /**
   * 같은 발행처의 자료라도 웹사이트와 SNS 등 입수 경로를 구분함.
   *
   * @return 문서가 공개된 매체의 분류
   */
  public String channel() { return channel; }

  /**
   * 원문의 발행 시점과 관리자가 출처를 검토한 시점을 구분함.
   *
   * @return 원문 발행 시각. 알 수 없으면 {@code null}
   */
  public Instant sourcePublishedAt() { return sourcePublishedAt; }
}
