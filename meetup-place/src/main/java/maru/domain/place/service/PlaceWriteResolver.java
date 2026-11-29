package maru.domain.place.service;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import maru.domain.member.entity.Member;
import maru.domain.place.dto.MeetingPoint;
import maru.domain.place.dto.MeetingPointReq;
import maru.domain.place.dto.PlaceCoordinates;
import maru.domain.place.dto.PlaceLookup;
import maru.domain.place.dto.PlacePin;
import maru.domain.place.dto.RegionHint;
import maru.global.i18n.AppLanguage;
import maru.global.response.exception.GeneralException;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import static maru.global.response.status.ErrorStatus.PLACE_INVALID;
import static maru.global.response.status.ErrorStatus.PLACE_INVALID_QUERY;

/**
 * 쓰기 요청의 장소 필드를 검사하고 좌표를 받는다(API 2절 쓰기 규칙). 컨트롤러가 트랜잭션을 열기 전에 부른다.
 * 상세 호출(최대 3초) 동안 방·회원 행 락을 쥐지 않게 하려는 것이다.
 */
@Component
@RequiredArgsConstructor
public class PlaceWriteResolver {

    public static final Pattern PLACE_ID = Pattern.compile("[A-Za-z0-9_-]{1,255}");
    private static final Pattern SESSION_TOKEN = Pattern.compile("[A-Za-z0-9_-]{1,36}");

    private final PlaceCoordinatesResolver coordinatesResolver;
    private final PlaceRegionResolver regionResolver;
    private final EntityManager entityManager;

    /**
     * 장소 컬럼 묶음(API 37절). 일정(ChatSchedule)과 번개(GroupChatRoom)는 가는 곳(PLACE)과 모이는 곳(MEETING)에 같은 필드 이름을 쓴다.
     */
    public enum Slot {
        PLACE("placeId", "placeLat", "placeLng", "placeRegion"),
        MEETING("meetingPlaceId", "meetingLat", "meetingLng", "meetingRegion");

        private final String select;

        Slot(String placeId, String lat, String lng, String region) {
            this.select = "e." + placeId + ", e." + lat + ", e." + lng + ", e." + region;
        }
    }

    private record Stored(String placeId, Double lat, Double lng, String region) {
        static final Stored NONE = new Stored(null, null, null, null);
    }

    /**
     * 새로 만드는 쓰기의 좌표와 지역(API 37절). forcedRegion 은 Kople 이 보낸 지역(우리 코드, 없으면 null)이다.
     * 지역은 저장할 좌표(핀 또는 Google 좌표)로 정한다. 좌표가 없으면 정하지 않는다.
     */
    public PlaceLookup lookup(Member member, String label, String placeId, String sessionToken, PlacePin pin,
                              String forcedRegion) {
        Optional<PlaceCoordinates> coordinates = resolve(member, label, placeId, sessionToken, pin);
        return new PlaceLookup(coordinates, region(pin, coordinates, forcedRegion, Stored.NONE));
    }

    /**
     * 고치는 쓰기. 좌표는 resolveForUpdate 와 같다. 지역은 좌표가 저장된 점에서 바뀔 때만 Google 에 묻는다.
     * 핀을 그대로 다시 보내는 수정(새 앱은 핀이 있으면 늘 보낸다)이 매번 역지오코딩을 부르지 않게 하려는 것이다.
     */
    public PlaceLookup lookupForUpdate(Member member, String label, String placeId, String sessionToken, PlacePin pin,
                                       String forcedRegion, Class<?> entityType, Long id, Slot slot) {
        validate(label, placeId, sessionToken, pin);
        // placeId·핀이 없으면 받을 좌표도 정할 지역도 없어 저장값을 읽지 않는다(제목만 고친 수정)
        Stored stored = placeId == null && pin == null ? Stored.NONE : stored(entityType, id, slot);
        Optional<PlaceCoordinates> coordinates = placeId == null || pin != null || placeId.equals(stored.placeId())
                ? Optional.empty()
                : coordinatesResolver.resolve(placeId, sessionToken, language(member.getId()));
        return new PlaceLookup(coordinates, region(pin, coordinates, forcedRegion, stored));
    }

    /** 모이는 곳(API 37절). 요청에 없으면(null) 아무것도 받지 않는다. */
    public PlaceLookup lookupMeeting(Member member, MeetingPointReq req) {
        if (req == null) {
            return PlaceLookup.NONE;
        }
        MeetingPoint.validate(req);
        return lookup(member, req.trimmedLabel(), req.placeId(), req.placeSessionToken(), req.placePin(), null);
    }

    public PlaceLookup lookupMeetingForUpdate(Member member, MeetingPointReq req, Class<?> entityType, Long id) {
        if (req == null) {
            return PlaceLookup.NONE;
        }
        MeetingPoint.validate(req);
        return lookupForUpdate(member, req.trimmedLabel(), req.placeId(), req.placeSessionToken(), req.placePin(), null,
                entityType, id, Slot.MEETING);
    }

    private RegionHint region(PlacePin pin, Optional<PlaceCoordinates> coordinates, String forcedRegion, Stored stored) {
        if (forcedRegion != null) {
            return RegionHint.forced(forcedRegion);
        }
        Double lat = pin != null ? pin.lat() : coordinates.map(PlaceCoordinates::lat).orElse(null);
        Double lng = pin != null ? pin.lng() : coordinates.map(PlaceCoordinates::lng).orElse(null);
        if (lat == null || lng == null) {
            return null;
        }
        if (lat.equals(stored.lat()) && lng.equals(stored.lng()) && stored.region() != null) {
            return new RegionHint(lat, lng, stored.region());
        }
        return new RegionHint(lat, lng, regionResolver.regionOf(lat, lng));
    }

    private Stored stored(Class<?> entityType, Long id, Slot slot) {
        return entityManager
                .createQuery("select " + slot.select + " from " + entityType.getSimpleName() + " e where e.id = :id", Object[].class)
                .setParameter("id", id)
                .getResultList()
                .stream()
                .findFirst()
                .map(r -> new Stored((String) r[0], (Double) r[1], (Double) r[2], (String) r[3]))
                .orElse(Stored.NONE);
    }

    public Optional<PlaceCoordinates> resolve(Member member, String label, String placeId, String sessionToken) {
        return resolve(member, label, placeId, sessionToken, null);
    }

    /** 새로 만드는 쓰기. 핀이 오면 좌표는 핀이라 Google 을 부르지 않는다. */
    public Optional<PlaceCoordinates> resolve(Member member, String label, String placeId, String sessionToken, PlacePin pin) {
        validate(label, placeId, sessionToken, pin);
        if (placeId == null || pin != null) {
            return Optional.empty();
        }
        return coordinatesResolver.resolve(placeId, sessionToken, language(member.getId()));
    }

    public Optional<PlaceCoordinates> resolveForUpdate(Member member, String label, String placeId, String sessionToken,
                                                       Class<?> entityType, Long id) {
        return resolveForUpdate(member, label, placeId, sessionToken, null, entityType, id);
    }

    /**
     * 수정. placeId 가 저장값과 같으면 Google 을 다시 부르지 않는다(라벨만 고치는 수정).
     * entityType 은 placeId 컬럼을 가진 엔티티(ChatSchedule·GroupChatRoom)다. 저장값은 트랜잭션 밖에서 한 번 읽는다.
     */
    public Optional<PlaceCoordinates> resolveForUpdate(Member member, String label, String placeId, String sessionToken,
                                                       PlacePin pin, Class<?> entityType, Long id) {
        validate(label, placeId, sessionToken, pin);
        if (placeId == null || pin != null || placeId.equals(storedPlaceId(entityType, id))) {
            return Optional.empty();
        }
        return coordinatesResolver.resolve(placeId, sessionToken, language(member.getId()));
    }

    private String storedPlaceId(Class<?> entityType, Long id) {
        return entityManager
                .createQuery("select e.placeId from " + entityType.getSimpleName() + " e where e.id = :id", String.class)
                .setParameter("id", id)
                .getResultList()
                .stream()
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    public static void validate(String label, String placeId, String sessionToken) {
        validate(label, placeId, sessionToken, null);
    }

    /** 핀도 placeId 처럼 라벨이 있어야 한다. */
    public static void validate(String label, String placeId, String sessionToken, PlacePin pin) {
        if (pin != null && (!pin.valid() || label == null || label.isBlank())) {
            throw new GeneralException(PLACE_INVALID);
        }
        if (placeId == null) {
            if (sessionToken != null) {
                throw new GeneralException(PLACE_INVALID);
            }
            return;
        }
        if (!PLACE_ID.matcher(placeId).matches() || label == null || label.isBlank()) {
            throw new GeneralException(PLACE_INVALID);
        }
        if (sessionToken != null && !SESSION_TOKEN.matcher(sessionToken).matches()) {
            throw new GeneralException(PLACE_INVALID_QUERY);
        }
    }

    private AppLanguage language(Long memberId) {
        return AppLanguage.resolve(entityManager
                .createQuery("select p.language from Profile p where p.member.id = :memberId", String.class)
                .setParameter("memberId", memberId)
                .getResultList().stream()
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null));
    }
}
