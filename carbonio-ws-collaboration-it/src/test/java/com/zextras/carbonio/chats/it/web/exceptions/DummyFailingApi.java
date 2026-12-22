// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.web.exceptions;

import com.zextras.carbonio.chats.core.exception.NotFoundException;
import jakarta.validation.constraints.Min;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;

@Path("/dummy/failing")
public class DummyFailingApi {

  @GET
  @Path("/{id}/unexpected")
  public Response unexpected(@PathParam("id") String id) {
    throw new IllegalStateException("boom " + id);
  }

  @DELETE
  @Path("/{id : [a-z0-9]+}")
  public Response unexpectedOnDelete(@PathParam("id") String id) {
    throw new NullPointerException();
  }

  @GET
  @Path("/{id}/missing")
  public Response missing(@PathParam("id") String id) {
    throw new NotFoundException("missing " + id);
  }

  @GET
  @Path("/validated")
  public Response validated(@QueryParam("n") @Min(1) int n) {
    return Response.ok().build();
  }

  @GET
  @Path("/ok")
  public Response ok() {
    return Response.ok().build();
  }
}
