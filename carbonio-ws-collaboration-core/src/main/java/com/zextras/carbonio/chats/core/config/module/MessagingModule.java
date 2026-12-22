// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.config.module;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.ExceptionHandler;
import com.rabbitmq.client.TopologyRecoveryException;
import com.rabbitmq.client.impl.DefaultExceptionHandler;
import com.rabbitmq.client.impl.MicrometerMetricsCollector;
import com.zextras.carbonio.chats.core.config.AppConfig;
import com.zextras.carbonio.chats.core.config.ConfigName;
import com.zextras.carbonio.chats.core.exception.EventDispatcherException;
import com.zextras.carbonio.chats.core.infrastructure.event.EventDispatcher;
import com.zextras.carbonio.chats.core.infrastructure.event.impl.EventDispatcherRabbitMq;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerMonitor;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.web.socket.EventListener;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.TimeoutException;

public class MessagingModule extends AbstractModule {

  @Override
  protected void configure() {
    bind(EventDispatcher.class).to(EventDispatcherRabbitMq.class);
    bind(EventListener.class);
    bind(VideoServerMonitor.class);
  }

  @Singleton
  @Provides
  ConnectionFactory getRabbitMqConnectionFactory(AppConfig appConfig, MeterRegistry meterRegistry) {
    ConnectionFactory factory = new ConnectionFactory();
    factory.setHost(appConfig.get(String.class, ConfigName.EVENT_DISPATCHER_HOST).orElseThrow());
    factory.setPort(appConfig.get(Integer.class, ConfigName.EVENT_DISPATCHER_PORT).orElseThrow());
    factory.setUsername(
        appConfig.get(String.class, ConfigName.EVENT_DISPATCHER_USER_USERNAME).orElseThrow());
    factory.setPassword(
        appConfig.get(String.class, ConfigName.EVENT_DISPATCHER_USER_PASSWORD).orElseThrow());
    factory.setVirtualHost(appConfig.get(String.class, ConfigName.VIRTUAL_HOST).orElse("/"));
    factory.setRequestedHeartbeat(
        appConfig.get(Integer.class, ConfigName.REQUESTED_HEARTBEAT_IN_SEC).orElse(10));
    factory.setNetworkRecoveryInterval(
        appConfig.get(Integer.class, ConfigName.NETWORK_RECOVERY_INTERVAL_IN_MILLI).orElse(10000));
    factory.setConnectionTimeout(
        appConfig.get(Integer.class, ConfigName.CONNECTION_TIMEOUT_IN_MILLI).orElse(60000));
    factory.setAutomaticRecoveryEnabled(true);
    factory.setTopologyRecoveryEnabled(true);
    factory.setExceptionHandler(exitOnFailedTopologyRecovery());
    factory.setMetricsCollector(new MicrometerMetricsCollector(meterRegistry));
    return factory;
  }

  private static ExceptionHandler exitOnFailedTopologyRecovery() {
    return new DefaultExceptionHandler() {
      @Override
      public void handleTopologyRecoveryException(
          Connection connection, Channel channel, TopologyRecoveryException exception) {
        ChatsLogger.error(
            "Could not declare the queues and consumers again after a broker outage, exiting",
            exception);
        // on another thread: System.exit waits for the shutdown hooks that close the connections
        Thread.ofPlatform().name("Exit after a failed broker recovery").start(() -> System.exit(1));
      }
    };
  }

  @Singleton
  @Provides
  @Named("publisher")
  Connection getPublisherConnection(ConnectionFactory factory) {
    return connect(factory, "publisher");
  }

  @Singleton
  @Provides
  @Named("consumer")
  Connection getConsumerConnection(ConnectionFactory factory) {
    return connect(factory, "consumer");
  }

  @Singleton
  @Provides
  @Named("videoserver")
  Connection getVideoServerConnection(ConnectionFactory factory) {
    return connect(factory, "videoserver");
  }

  private static Connection connect(ConnectionFactory factory, String role) {
    try {
      return factory.newConnection(connectionName(role));
    } catch (IOException | TimeoutException e) {
      throw new EventDispatcherException("Could not connect to the message broker as " + role, e);
    }
  }

  private static String connectionName(String role) {
    try {
      return "carbonio-ws-collaboration-" + role + "@" + InetAddress.getLocalHost().getHostName();
    } catch (UnknownHostException e) {
      return "carbonio-ws-collaboration-" + role;
    }
  }

  @Singleton
  @Provides
  @Named("videoserver")
  private Channel getVideoServerChannel(@Named("videoserver") Connection connection) {
    if (connection == null || !connection.isOpen()) {
      throw new EventDispatcherException("Message broker connection is not up!");
    }
    try {
      return connection.createChannel();
    } catch (IOException e) {
      throw new EventDispatcherException(
          "Could not create channel on message broker connection", e);
    }
  }
}
