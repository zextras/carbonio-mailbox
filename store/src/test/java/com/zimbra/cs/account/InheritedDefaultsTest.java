/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zimbra.cs.account;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.account.ZAttrProvisioning;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class InheritedDefaultsTest extends MailboxTestSuite {

	private static final String SERVER_ATTR = ZAttrProvisioning.A_zimbraAdminPort;
	private static final String OTHER_SERVER_ATTR = ZAttrProvisioning.A_zimbraMailPort;
	private static final String DOMAIN_ATTR = ZAttrProvisioning.A_zimbraPublicServiceHostname;
	private static final String ACCOUNT_ATTR = ZAttrProvisioning.A_zimbraPrefTimeZoneId;

	@Test
	void serverKeepsInheritedValueWhileConfigIsRefreshed() {
		final Map<String, Object> attrs = Map.of(SERVER_ATTR, "7071");
		final Config config = new Config(attrs, null);
		final Server server = serverOf(config);

		assertEquals(Set.of("7071"),
				valuesSeenDuringRefresh(config, attrs, () -> server.getAttr(SERVER_ATTR)));
	}

	@Test
	void serverNeverMissesInheritedValueWhileAnotherThreadRefreshesConfig() {
		final Map<String, Object> attrs = Map.of(SERVER_ATTR, "7071");
		final Config config = new Config(attrs, null);
		final Server server = serverOf(config);

		final CompletableFuture<Void> refreshes = CompletableFuture.runAsync(
				() -> IntStream.range(0, 5_000).forEach(ignored -> config.setAttrs(attrs)));
		final Set<Optional<String>> seen =
				Stream.generate(() -> Optional.ofNullable(server.getAttr(SERVER_ATTR)))
						.takeWhile(value -> !refreshes.isDone())
						.collect(Collectors.toSet());
		refreshes.join();

		assertEquals(Set.of(Optional.of("7071")), seen);
	}

	@Test
	void domainKeepsInheritedValueWhileConfigIsRefreshed() {
		final Map<String, Object> attrs = Map.of(DOMAIN_ATTR, "mail.test.com");
		final Config config = new Config(attrs, null);
		final Domain domain = new Domain("test.com", "domain-id", Map.of(), config.getDomainDefaults(), null);

		assertEquals(Set.of("mail.test.com"),
				valuesSeenDuringRefresh(config, attrs, () -> domain.getAttr(DOMAIN_ATTR)));
	}

	@Test
	void accountDefaultsStayAvailableWhileCosIsRefreshed() {
		final Map<String, Object> attrs = Map.of(ACCOUNT_ATTR, "Europe/Rome");
		final Cos cos = new Cos("cos", "cos-id", attrs, null);

		assertEquals(Set.of("Europe/Rome"),
				valuesSeenDuringRefresh(cos, attrs, () -> cos.getAccountDefaults().get(ACCOUNT_ATTR)));
	}

	@Test
	void accountDefaultsStayAvailableWhileDomainIsRefreshed() {
		final Map<String, Object> attrs = Map.of(ACCOUNT_ATTR, "Europe/Rome");
		final Domain domain = new Domain("test.com", "domain-id", attrs, Map.of(), null);

		assertEquals(Set.of("Europe/Rome"),
				valuesSeenDuringRefresh(domain, attrs,
						() -> domain.getAccountDefaults().get(ACCOUNT_ATTR)));
	}

	@Test
	void inheritedAttributesCanBeListedWhileConfigAddsOne() {
		final Config config = new Config(Map.of(SERVER_ATTR, "7071"), null);
		final var defaults = config.getServerDefaults().entrySet().iterator();

		config.setAttrs(Map.of(SERVER_ATTR, "7071", OTHER_SERVER_ATTR, "8080"));

		assertEquals(Map.entry(SERVER_ATTR, "7071"), defaults.next());
	}

	@Test
	void loadedServerSeesChangedAddedAndRemovedConfigValues() {
		final Config config = new Config(Map.of(SERVER_ATTR, "7071"), null);
		final Server server = serverOf(config);

		config.setAttrs(Map.of(SERVER_ATTR, "7072", OTHER_SERVER_ATTR, "8080"));
		assertEquals("7072", server.getAttr(SERVER_ATTR));
		assertEquals("8080", server.getAttr(OTHER_SERVER_ATTR));

		config.setAttrs(Map.of(OTHER_SERVER_ATTR, "8080"));
		assertNull(server.getAttr(SERVER_ATTR));
		assertEquals("8080", server.getAttr(OTHER_SERVER_ATTR));
	}

	@Test
	void defaultOfNullNameIsNull() {
		final Server server = serverOf(new Config(Map.of(SERVER_ATTR, "7071"), null));

		assertNull(server.getAttrDefault(null));
	}

	@Test
	void overrideWinsOverDefaultAndDefaultWinsOverSecondaryDefault() {
		final Server server = serverOf(new Config(Map.of(), null));
		final Map<String, Object> defaults = Map.of(SERVER_ATTR, "default");
		final Map<String, Object> secondary = Map.of(SERVER_ATTR, "secondary");

		server.setAttrs(Map.of(), defaults, secondary, Map.of(SERVER_ATTR, "override"));
		assertEquals("override", server.getAttrDefault(SERVER_ATTR));

		server.setAttrs(Map.of(), defaults, secondary, null);
		assertEquals("default", server.getAttrDefault(SERVER_ATTR));

		server.setAttrs(Map.of(), null, secondary, null);
		assertEquals("secondary", server.getAttrDefault(SERVER_ATTR));
	}

	private static Server serverOf(Config config) {
		return new Server("localhost", "server-id", Map.of(), config.getServerDefaults(), null);
	}

	private static Set<Object> valuesSeenDuringRefresh(
			Entry entry, Map<String, Object> attrs, Supplier<Object> inheritedValue) {
		final Set<Object> seen = new HashSet<>();
		entry.setAttrs(new HashMap<>(attrs) {
			@Override
			public Object get(Object name) {
				seen.add(inheritedValue.get());
				return super.get(name);
			}
		});
		return seen;
	}
}
