package com.tripee.backend.entity.admin;

import jakarta.persistence.*;
import java.time.Instant;

/** 도시별 사진의 저장 키와 출처, 이용 조건, 권리 확인 시각을 매핑함. */
@Entity
@Table(name = "photo_asset")
public class PhotoAssetEntity {
  /** 사진을 등록할 때 DB가 발급하며 여러 버전에서 재사용할 수 있는 자산 ID. */
  @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
  /** 다른 도시의 초안에 사진이 잘못 연결되지 않도록 구분하는 소유 도시 ID. */
  @Column(name = "city_id") private Long cityId;
  /** 패널용 가공 파일의 내부 저장 키로 공개 응답에는 사진 ID 기반 URL을 사용함. */
  @Column(name = "storage_key") private String storageKey;
  /** 사진이 게시된 외부 원문 주소. 직접 촬영한 사진에는 없을 수 있음. */
  @Column(name = "source_url") private String sourceUrl;
  /** 사진 사용 조건에 따라 표시할 촬영자 또는 저작자명. */
  @Column(name = "creator_name") private String creatorName;
  /** 버전을 포함한 이용 허가 명칭. 직접 촬영 등에는 없을 수 있음. */
  @Column(name = "license_name") private String licenseName;
  /** 등록한 라이선스의 적용 조건을 대조할 공식 주소. */
  @Column(name = "license_url") private String licenseUrl;
  /** 사용 근거와 조건을 확인하기 위해 관리자가 기록한 내부 메모. */
  @Column(name = "usage_note") private String usageNote;
  /** 검수가 완료된 시각. 긴급 차단 시 비워 재검수 전 노출을 막음. */
  @Column(name = "rights_checked_at") private Instant rightsCheckedAt;

  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected PhotoAssetEntity() {}
  /**
   * 등록할 사진의 저장 위치와 권리 정보를 구성함. 도시 버전에 사진을 연결하는 작업은 별도임.
   *
   * @param cityId 소유 도시 ID
   * @param storageKey 저장소에 기록한 패널용 사진의 상대 키
   * @param sourceUrl 외부 이미지 출처 URL 또는 {@code null}
   * @param creatorName 저작자 표시명
   * @param licenseName 적용할 라이선스 이름
   * @param licenseUrl 라이선스의 공식 원문 주소
   * @param usageNote 사진 이용을 허용하는 근거 메모
   * @param rightsCheckedAt 권리 확인을 마친 시각. 미검수이면 {@code null}
   */
  public PhotoAssetEntity(long cityId, String storageKey, String sourceUrl, String creatorName,
                          String licenseName, String licenseUrl, String usageNote, Instant rightsCheckedAt) {
    this.cityId = cityId;
    this.storageKey = storageKey;
    this.sourceUrl = sourceUrl;
    this.creatorName = creatorName;
    this.licenseName = licenseName;
    this.licenseUrl = licenseUrl;
    this.usageNote = usageNote;
    this.rightsCheckedAt = rightsCheckedAt;
  }

  /**
   * 도시의 여러 버전에서 같은 사진을 참조할 때 사용함.
   *
   * @return DB가 발급한 사진 ID. 영속화 전에는 {@code null} 가능
   */
  public Long id() { return id; }

  /**
   * 편집 중인 도시와 사진의 소유 도시를 대조할 때 사용함.
   *
   * @return 사진을 재사용할 수 있는 소유 도시 ID
   */
  public Long cityId() { return cityId; }

  /**
   * 권리 검수 시 대조할 원문 위치를 제공함.
   *
   * @return 외부 출처 주소 또는 {@code null}
   */
  public String sourceUrl() { return sourceUrl; }

  /**
   * 촬영자나 저작자를 표시할 때 사용함.
   *
   * @return 저작자 표시명 또는 {@code null}
   */
  public String creatorName() { return creatorName; }

  /**
   * 사진에 적용된 이용 조건의 종류와 버전을 식별함.
   *
   * @return 이용 허가 명칭 또는 {@code null}
   */
  public String licenseName() { return licenseName; }

  /**
   * 라이선스 이름이 가리키는 이용 조건을 확인할 때 사용함.
   *
   * @return 공식 이용 조건 URL 또는 {@code null}
   */
  public String licenseUrl() { return licenseUrl; }

  /**
   * 외부 라이선스가 없는 직접 촬영 사진 등의 사용 근거를 확인함.
   *
   * @return 권리 검수용 이용 근거 메모 또는 {@code null}
   */
  public String usageNote() { return usageNote; }

  /**
   * 마지막 권리 확인 시점을 읽음. 현재 공개 가능 여부는 차단 상태도 함께 확인해야 함.
   *
   * @return 권리 확인 시각. 미검수 또는 검수 취소 상태는 {@code null}
   */
  public Instant rightsCheckedAt() { return rightsCheckedAt; }
}
