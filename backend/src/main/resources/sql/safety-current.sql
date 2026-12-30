jsonb_build_object(
    -- 도시와 국가 조회에서 공유하는 표현식으로, 게시본이 없으면 버전은 null이고 검토 상태는 미확인임.
    'revisionId', sr.id::text,
    'reviewState', COALESCE(sr.review_state, 'UNVERIFIED'),
    'publishedAt', to_char(sr.published_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'publishedBy', CASE WHEN a.id IS NULL THEN NULL ELSE
        jsonb_build_object('id', a.id::text, 'displayName', a.display_name)
    END,
    -- SafetyRepository에서 전달한 버전 행 sr을 기준으로 항목을 표시 순서대로 묶으며, 항목이 없으면 빈 배열을 반환함.
    'items', COALESCE((
        SELECT jsonb_agg(
            jsonb_build_object(
                'id', i.id::text,
                'kind', i.kind,
                'assessment', i.assessment,
                'officialLevel', i.official_level,
                'scopeType', i.scope_type,
                'originalScopeText', i.original_scope_text,
                'cityCoverage', i.city_coverage,
                'cityScopeNote', i.city_scope_note,
                'title', i.title,
                'body', i.body,
                'displayOrder', i.display_order,
                'effectiveFrom', to_char(i.effective_from AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                'effectiveUntil', to_char(i.effective_until AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                'reliabilityStatus', i.reliability_status,
                'conflictSummary', i.conflict_summary,
                'exceptionReason', i.exception_reason,
                -- 재검토 화면에서 근거를 대조할 수 있도록 문서 발행 정보와 항목별 검수 정보를 함께 제공함.
                'sources', COALESCE((
                    SELECT jsonb_agg(
                        jsonb_build_object(
                            'sourceDocument', jsonb_build_object(
                                'id', d.id::text,
                                'url', d.url,
                                'title', d.title,
                                'publisher', d.publisher,
                                'publisherType', d.publisher_type,
                                'channel', d.channel,
                                'sourcePublishedAt', to_char(d.source_published_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                                'createdAt', to_char(d.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                            ),
                            'evidenceNote', ss.evidence_note,
                            'evidenceExcerpt', ss.evidence_excerpt,
                            'checkedAt', to_char(ss.checked_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                            'checkedBy', CASE WHEN reviewer.id IS NULL THEN NULL ELSE
                                jsonb_build_object('id', reviewer.id::text, 'displayName', reviewer.display_name)
                            END
                        ) ORDER BY d.id
                    )
                    FROM safety_source ss
                    JOIN source_document d ON d.id = ss.source_document_id
                    -- 출처가 등록만 되고 검수되지 않은 경우에도 문서를 남기고 검수자는 null로 표현함.
                    LEFT JOIN admin_account reviewer ON reviewer.id = ss.checked_by
                    WHERE ss.safety_item_id = i.id
                ), '[]'::jsonb)
            ) ORDER BY i.display_order
        )
        FROM safety_item i
        WHERE i.safety_revision_id = sr.id
    ), '[]'::jsonb)
)
