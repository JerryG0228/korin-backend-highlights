package maru.domain.place.dto;

import maru.domain.place.service.PlaceWriteResolver;
import maru.global.response.exception.GeneralException;

import java.util.Objects;

import static maru.global.response.status.ErrorStatus.PLACE_INVALID;

/** 저장된 모이는 곳(API 37절). label 이 없으면 모이는 곳이 없다. */
public record MeetingPoint(String label, PlaceFields fields, String detail) {

    public static final MeetingPoint NONE = new MeetingPoint(null, PlaceFields.NONE, null);

    /** 요청 모양 검사(트랜잭션 밖에서도 부른다). 규칙은 장소와 같고 라벨은 200자까지다. */
    public static void validate(MeetingPointReq req) {
        if (req == null) {
            return;
        }
        String label = req.trimmedLabel();
        if (label != null && label.length() > MeetingPointReq.LABEL_MAX) {
            throw new GeneralException(PLACE_INVALID);
        }
        PlaceWriteResolver.validate(label, req.placeId(), req.placeSessionToken(), req.placePin());
    }

    /**
     * 요청을 받은 다음 값. req 가 null(생략)이면 그대로다. 라벨이 비었으면 비운다. 그 밖은 장소 쓰기 규칙(API 2·31·33절)을
     * 모이는 곳 컬럼에 그대로 쓴다. lookup 은 트랜잭션 밖에서 받은 좌표와 지역이다.
     */
    public MeetingPoint next(MeetingPointReq req, PlaceLookup lookup) {
        if (req == null) {
            return this;
        }
        validate(req);
        String nextLabel = req.trimmedLabel();
        if (nextLabel == null) {
            return NONE;
        }
        boolean labelChanged = !Objects.equals(nextLabel, label);
        PlaceFields nextFields = fields.next(labelChanged, req.placeId(), req.placePin(), lookup.coordinates())
                .withRegion(lookup.region(), true);
        boolean placeChanged = labelChanged || !Objects.equals(nextFields.placeId(), fields.placeId());
        return new MeetingPoint(nextLabel, nextFields, PlaceFields.nextDetail(nextLabel, placeChanged, detail, req.detail()));
    }

    /** 응답 모양(장소와 같다). region 은 보는 사람 언어의 지역명이다. */
    public PlaceRes toRes(String regionLabel) {
        return PlaceRes.of(label, fields.placeId(), fields.lat(), fields.lng(), fields.coordsSource(), detail, regionLabel);
    }
}
