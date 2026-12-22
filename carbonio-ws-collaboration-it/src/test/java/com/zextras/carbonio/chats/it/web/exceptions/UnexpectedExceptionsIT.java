// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.web.exceptions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.carbonio.chats.it.annotations.ApiIntegrationTest;
import com.zextras.carbonio.chats.it.tools.ResteasyRequestDispatcher;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URISyntaxException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@ApiIntegrationTest
class UnexpectedExceptionsIT {

  private static final String METER = "carbonio.unexpected.exceptions";

  private final ResteasyRequestDispatcher dispatcher;
  private final CompositeMeterRegistry composite;
  private SimpleMeterRegistry child;

  public UnexpectedExceptionsIT(ResteasyRequestDispatcher dispatcher, MeterRegistry registry) {
    this.dispatcher = dispatcher;
    this.composite = (CompositeMeterRegistry) registry;
  }

  @BeforeEach
  void setUp() {
    child = new SimpleMeterRegistry();
    composite.add(child);
    dispatcher.getRegistry().addSingletonResource(new DummyFailingApi());
  }

  @AfterEach
  void tearDown() {
    composite.remove(child);
  }

  private double total() {
    return child.find(METER).counters().stream().mapToDouble(Counter::count).sum();
  }

  private String series() {
    return child.find(METER).counters().stream()
        .filter(c -> c.count() > 0)
        .map(c -> c.getId().getTags() + "=" + c.count())
        .toList()
        .toString();
  }

  private double count(String call, String exception) {
    Counter counter =
        child
            .find(METER)
            .tags("api", "rest", "call", call, "exception", exception)
            .counter();
    return counter == null ? 0.0 : counter.count();
  }

  @Test
  @DisplayName("An unexpected exception is counted once with the route template and the class")
  void unexpectedExceptionIsCounted() throws URISyntaxException {
    assertEquals(500, dispatcher.get("/dummy/failing/abc/unexpected").getStatus());

    assertEquals(1.0, total(), this::series);
    assertEquals(1.0, count("GET /dummy/failing/{id}/unexpected", "IllegalStateException"));

    assertEquals(500, dispatcher.get("/dummy/failing/xyz/unexpected").getStatus());
    assertEquals(2.0, count("GET /dummy/failing/{id}/unexpected", "IllegalStateException"));
  }

  @Test
  @DisplayName("The method is the real one and regex parameters are normalized in the template")
  void methodAndRegexTemplate() throws URISyntaxException {
    assertEquals(500, dispatcher.delete("/dummy/failing/a1", null).getStatus());

    assertEquals(1.0, total(), this::series);
    assertEquals(1.0, count("DELETE /dummy/failing/{id}", "NullPointerException"));
  }

  @Test
  @DisplayName("Handled failures are not counted")
  void expectedFailuresAreNotCounted() throws URISyntaxException {
    assertEquals(404, dispatcher.get("/dummy/failing/abc/missing").getStatus());
    assertEquals(400, dispatcher.get("/dummy/failing/validated?n=0").getStatus());
    assertEquals(404, dispatcher.get("/dummy/failing/nothing/here/at/all").getStatus());
    assertEquals(405, dispatcher.post("/dummy/failing/ok", null).getStatus());
    assertEquals(200, dispatcher.get("/dummy/failing/ok").getStatus());

    assertEquals(0.0, total(), this::series);
  }
}
