package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.Header;
import org.postfly.events.EventDeliveries.DeliveryCounts;
import org.postfly.events.EventDeliveries.DeliveryView;

/**
 * What {@link EventService} makes of what the database gives it, also when an event goes away
 * between two of its reads, which a request over HTTP cannot show. The database is not here: {@link
 * EventPageQueryTests} has the queries, {@link EventListTests} and {@link EventEndpointTests} have
 * the whole.
 */
class EventServiceTests {

    private static final Instant NOON = Instant.parse("2026-03-01T12:00:00Z");
    private static final UUID SOURCE = UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000aa");

    private final EventRepository events = mock(EventRepository.class);
    private final EventDeliveries deliveries = mock(EventDeliveries.class);
    private final EventService service = new EventService(events, deliveries);

    private record Place(UUID id, Instant receivedAt) implements EventPlace {

        @Override
        public UUID getId() {
            return id;
        }

        @Override
        public Instant getReceivedAt() {
            return receivedAt;
        }
    }

    // A page

    @Test
    void pageAsksForOneEventMoreThanItShowsAndGoesOnAfterTheLastOneShown() {
        List<Place> places = places(4);
        thereAre(places, 3 + 1);
        allAreFound(places.subList(0, 3));

        EventService.Page page = service.page(query(3));

        assertThat(page.events())
                .extracting(listed -> listed.event().id())
                .containsExactly(places.get(0).id(), places.get(1).id(), places.get(2).id());
        assertThat(page.next())
                .as("the place of the last event shown, not of the one more")
                .isEqualTo(new EventCursor(places.get(2).receivedAt(), places.get(2).id()));
        verify(events).findSummaries(ids(places.subList(0, 3)));
        verify(deliveries).countsOf(ids(places.subList(0, 3)));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void pageThatIsNotFullerThanItsLimitIsTheLastOne(int found) {
        List<Place> places = places(found);
        thereAre(places, 3 + 1);
        allAreFound(places);

        EventService.Page page = service.page(query(3));

        assertThat(page.events()).hasSize(found);
        assertThat(page.next()).isNull();
    }

    @Test
    void pageWithoutEventsAsksNothingMore() {
        thereAre(List.of(), 50 + 1);

        EventService.Page page = service.page(query(50));

        assertThat(page.events()).isEmpty();
        assertThat(page.next()).isNull();
        verify(events, never()).findSummaries(any());
        verifyNoInteractions(deliveries);
    }

    @Test
    void eventsAreInTheOrderOfTheirPlacesHoweverTheyAreFound() {
        List<Place> places = places(3);
        thereAre(places, 10 + 1);
        when(events.findSummaries(ids(places)))
                .thenReturn(
                        List.of(
                                summary(places.get(2)),
                                summary(places.get(0)),
                                summary(places.get(1))));

        EventService.Page page = service.page(query(10));

        assertThat(page.events())
                .extracting(listed -> listed.event().id())
                .containsExactlyElementsOf(ids(places));
    }

    @Test
    void eventIsListedWithTheCountsOfItsDeliveriesAndWithZeroesIfItHasNone() {
        List<Place> places = places(2);
        thereAre(places, 10 + 1);
        allAreFound(places);
        DeliveryCounts counts = new DeliveryCounts(3, 0, 0, 1, 1, 1, 0);
        when(deliveries.countsOf(ids(places))).thenReturn(Map.of(places.get(1).id(), counts));

        EventService.Page page = service.page(query(10));

        assertThat(page.events().get(0).deliveries()).isEqualTo(DeliveryCounts.NONE);
        assertThat(page.events().get(1).deliveries()).isEqualTo(counts);
        assertThat(page.events().get(1).event()).isEqualTo(summary(places.get(1)));
    }

    // An event that goes away while a page is read

    @Test
    void eventThatWasDeletedSinceItsPlaceWasReadIsLeftOut() {
        List<Place> places = places(4);
        thereAre(places, 3 + 1);
        when(events.findSummaries(ids(places.subList(0, 3))))
                .thenReturn(List.of(summary(places.get(0)), summary(places.get(2))));

        EventService.Page page = service.page(query(3));

        assertThat(page.events())
                .extracting(listed -> listed.event().id())
                .containsExactly(places.get(0).id(), places.get(2).id());
        assertThat(page.next())
                .isEqualTo(new EventCursor(places.get(2).receivedAt(), places.get(2).id()));
    }

    /** The next page starts behind this one, whether its last event is still there or not. */
    @Test
    void pageGoesOnAfterItsLastPlaceAlsoWhenTheEventThereIsGone() {
        List<Place> places = places(4);
        thereAre(places, 3 + 1);
        when(events.findSummaries(ids(places.subList(0, 3))))
                .thenReturn(List.of(summary(places.get(0))));

        EventService.Page page = service.page(query(3));

        assertThat(page.events()).hasSize(1);
        assertThat(page.next())
                .isEqualTo(new EventCursor(places.get(2).receivedAt(), places.get(2).id()));
    }

    /** A page without events is not the end of the list while there are events behind it. */
    @Test
    void pageWhoseEventsAreAllGoneStillSaysWhereTheNextOneStarts() {
        List<Place> places = places(4);
        thereAre(places, 3 + 1);
        when(events.findSummaries(ids(places.subList(0, 3)))).thenReturn(List.of());

        EventService.Page page = service.page(query(3));

        assertThat(page.events()).isEmpty();
        assertThat(page.next())
                .isEqualTo(new EventCursor(places.get(2).receivedAt(), places.get(2).id()));
    }

    @Test
    void lastPageWhoseEventsAreAllGoneIsAnEmptyLastPage() {
        List<Place> places = places(2);
        thereAre(places, 3 + 1);
        when(events.findSummaries(ids(places))).thenReturn(List.of());

        EventService.Page page = service.page(query(3));

        assertThat(page.events()).isEmpty();
        assertThat(page.next()).isNull();
    }

    // What a page is asked for

    @Test
    void everyLimitOfTheQueryGoesToTheDatabase() {
        Instant from = NOON.minusSeconds(60);
        Instant to = NOON.plusSeconds(60);
        UUID lastId = UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000bb");
        EventCursor after = new EventCursor(NOON, lastId);

        service.page(new EventService.Query(SOURCE, "FAILED", from, to, "evt_1", after, 25));

        verify(events).findPage(SOURCE, from, to, "FAILED", "evt_1", null, NOON, lastId, 26);
        verifyNoMoreInteractions(events);
    }

    @Test
    void queryThatLimitsNothingAsksForEveryEvent() {
        service.page(query(50));

        verify(events).findPage(null, null, null, null, null, null, null, null, 51);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "0193a6b2-7c1e-7000-8000-00000000000a",
                "0193A6B2-7C1E-7000-8000-00000000000A",
                "00000000-0000-0000-0000-000000000000"
            })
    void searchThatIsAnIdIsAlsoASearchForTheEventWithThatId(String search) {
        service.page(new EventService.Query(null, null, null, null, search, null, 50));

        verify(events)
                .findPage(
                        isNull(),
                        isNull(),
                        isNull(),
                        isNull(),
                        eq(search),
                        eq(UUID.fromString(search)),
                        isNull(),
                        isNull(),
                        eq(51));
    }

    /** {@code UUID.fromString} takes more than ids as they are written. A search does not. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "evt_1",
                "1-1-1-1-1",
                "0193a6b2-7c1e-7000-8000",
                "0193a6b27c1e700080000000000000aa",
                "0193a6b2-7c1e-7000-8000-00000000000g",
                "{0193a6b2-7c1e-7000-8000-00000000000a}",
                "0193a6b2-7c1e-7000-8000-00000000000a1"
            })
    void searchThatIsNoIdIsASearchForTextOnly(String search) {
        service.page(new EventService.Query(null, null, null, null, search, null, 50));

        verify(events)
                .findPage(
                        isNull(),
                        isNull(),
                        isNull(),
                        isNull(),
                        eq(search),
                        isNull(),
                        isNull(),
                        isNull(),
                        eq(51));
    }

    // One event

    @Test
    void eventIsFoundWithItsHeadersAndItsDeliveries() {
        Place place = places(1).getFirst();
        List<Header> headers = List.of(new Header("X-Tag", "a"), new Header("X-Tag", "b"));
        List<DeliveryView> history = List.of(delivery());
        when(events.findSummaries(List.of(place.id()))).thenReturn(List.of(summary(place)));
        when(events.findHeaders(place.id())).thenReturn(Optional.of(new EventHeaders(headers)));
        when(deliveries.of(place.id())).thenReturn(history);

        Optional<EventService.Detail> found = service.find(place.id());

        assertThat(found).contains(new EventService.Detail(summary(place), headers, history));
    }

    @Test
    void eventThatIsNotThereIsNotFoundAndNothingMoreIsAsked() {
        UUID id = UUID.randomUUID();
        when(events.findSummaries(List.of(id))).thenReturn(List.of());

        assertThat(service.find(id)).isEmpty();
        verify(events, never()).findHeaders(any());
        verifyNoInteractions(deliveries);
    }

    @Test
    void eventThatGoesAwayWhileItIsReadIsNotFound() {
        Place place = places(1).getFirst();
        when(events.findSummaries(List.of(place.id()))).thenReturn(List.of(summary(place)));
        when(events.findHeaders(place.id())).thenReturn(Optional.empty());
        when(deliveries.of(place.id())).thenReturn(List.of(delivery()));

        assertThat(service.find(place.id())).isEmpty();
    }

    @Test
    void noIdFindsNoEventAndNoBody() {
        assertThat(service.find(null)).isEmpty();
        assertThat(service.body(null)).isEmpty();
        verifyNoInteractions(events, deliveries);
    }

    @Test
    void bodyIsTheBodyOfTheEvent() {
        UUID id = UUID.randomUUID();
        EventBody body = new EventBody(new byte[] {1, 2, 3}, "application/json");
        when(events.findBody(id)).thenReturn(Optional.of(body));

        assertThat(service.body(id)).containsSame(body);
        assertThat(service.body(UUID.randomUUID())).isEmpty();
    }

    // Helpers

    private static EventService.Query query(int limit) {
        return new EventService.Query(null, null, null, null, null, null, limit);
    }

    /** Places in the order of a list: the newest first. */
    private static List<Place> places(int count) {
        List<Place> places = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            places.add(
                    new Place(
                            UUID.fromString("0193a6b2-7c1e-7000-8000-00000000000" + (9 - i)),
                            NOON.minusSeconds(i)));
        }
        return places;
    }

    private static List<UUID> ids(List<Place> places) {
        return places.stream().map(Place::id).toList();
    }

    /**
     * @param asked how many events the page must be asked for to get these. Asked for another
     *     number, it gets none.
     */
    private void thereAre(List<Place> places, int asked) {
        when(events.findPage(any(), any(), any(), any(), any(), any(), any(), any(), eq(asked)))
                .thenReturn(List.copyOf(places));
    }

    private void allAreFound(List<Place> places) {
        when(events.findSummaries(ids(places)))
                .thenReturn(places.stream().map(EventServiceTests::summary).toList());
    }

    private static EventSummary summary(Place place) {
        return new EventSummary(
                place.id(),
                SOURCE,
                null,
                "POST",
                "/in/orders",
                null,
                "application/json",
                2,
                true,
                place.receivedAt());
    }

    private static DeliveryView delivery() {
        return new DeliveryView(
                UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000dd"),
                UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000cc"),
                UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000ee"),
                "SUCCEEDED",
                "ingest",
                null,
                1,
                null,
                200,
                null,
                NOON,
                NOON,
                List.of());
    }
}
