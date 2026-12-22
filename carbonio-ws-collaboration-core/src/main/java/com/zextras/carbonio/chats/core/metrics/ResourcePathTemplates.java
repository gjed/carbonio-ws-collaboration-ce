// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import jakarta.ws.rs.Path;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class ResourcePathTemplates {

  public static final String UNKNOWN = "UNKNOWN";

  private static final Set<String> METHODS =
      Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
  private static final Pattern REGEX_PARAM = Pattern.compile("\\{\\s*(\\w+)\\s*:[^}]*}");

  private ResourcePathTemplates() {}

  public static String method(String method) {
    return method != null && METHODS.contains(method) ? method : UNKNOWN;
  }

  public static String template(Class<?> resourceClass, Method method) {
    String classPath = classPath(resourceClass).orElse("");
    String methodPath = methodPath(resourceClass, method).orElse("");
    String joined = "/" + trim(classPath) + "/" + trim(methodPath);
    joined = REGEX_PARAM.matcher(joined).replaceAll("{$1}").replaceAll("/+", "/");
    return joined.length() > 1 && joined.endsWith("/")
        ? joined.substring(0, joined.length() - 1)
        : joined;
  }

  private static String trim(String path) {
    return path.replaceAll("^/+|/+$", "");
  }

  private static Optional<String> classPath(Class<?> type) {
    if (type == null || type == Object.class) {
      return Optional.empty();
    }
    Path path = type.getAnnotation(Path.class);
    if (path != null) {
      return Optional.of(path.value());
    }
    Optional<String> fromSuper = classPath(type.getSuperclass());
    if (fromSuper.isPresent()) {
      return fromSuper;
    }
    return Arrays.stream(type.getInterfaces())
        .map(ResourcePathTemplates::classPath)
        .flatMap(Optional::stream)
        .findFirst();
  }

  private static Optional<String> methodPath(Class<?> type, Method method) {
    Path direct = method.getAnnotation(Path.class);
    if (direct != null) {
      return Optional.of(direct.value());
    }
    if (type == null || type == Object.class) {
      return Optional.empty();
    }
    Optional<String> fromSuper = declaredPath(type.getSuperclass(), method);
    if (fromSuper.isPresent()) {
      return fromSuper;
    }
    for (Class<?> iface : type.getInterfaces()) {
      Optional<String> fromInterface = declaredPath(iface, method);
      if (fromInterface.isPresent()) {
        return fromInterface;
      }
    }
    return Optional.empty();
  }

  private static Optional<String> declaredPath(Class<?> type, Method method) {
    if (type == null) {
      return Optional.empty();
    }
    try {
      Path path =
          type.getMethod(method.getName(), method.getParameterTypes()).getAnnotation(Path.class);
      if (path != null) {
        return Optional.of(path.value());
      }
    } catch (NoSuchMethodException ignored) {
    }
    return methodPath(type, method);
  }
}
