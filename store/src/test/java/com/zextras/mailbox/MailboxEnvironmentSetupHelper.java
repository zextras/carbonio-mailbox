package com.zextras.mailbox;

import static com.zimbra.cs.account.Provisioning.SERVICE_MAILCLIENT;

import com.zextras.mailbox.server.MailboxServer;
import com.zextras.mailbox.server.MailboxServerBuilder;
import com.zextras.mailbox.server.MailboxServerHooks;
import com.zextras.mailbox.util.InMemoryLdapServer;
import com.zextras.mailbox.util.InMemoryLdapServer.Builder;
import com.zextras.mailbox.util.PortUtil;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.ldap.LdapProvisioning;
import com.zextras.db.Db;
import com.zimbra.cs.db.TestMariaDB;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import javax.security.auth.x500.X500Principal;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/**
 * Wraps LC and system properties to configure the mailbox in a java class.
 * Starts an in memory LDAP and an HSQL DB.
 */
public class MailboxEnvironmentSetupHelper {

	private static final String APP_SERVER_NAME = "localhost";
	private static final int LDAP_PORT = PortUtil.findFreePort();
	private static InMemoryLdapServer sharedLdapServer;
	private int userHttpPort = 8080;
	private int userHttpsPort = 8443;
	private String domain = "test.com";
	private int adminPort = 7071;
	private int internalApiPort = PortUtil.findFreePort();
	private int authzApiPort = PortUtil.findFreePort();
	private final String mailboxHome;
	private final String timeZoneFile;
	private MailboxServerHooks hooks = MailboxServerHooks.NONE;

	public MailboxEnvironmentSetupHelper(String mailboxHome, String timeZoneFile) {
		this.mailboxHome = mailboxHome;
		this.timeZoneFile = timeZoneFile;
	}

	public MailboxEnvironmentSetupHelper withUserPort(int userPort) {
		this.userHttpPort = userPort;
		return this;
	}

	public MailboxEnvironmentSetupHelper withDomain(String domain) {
		this.domain = domain;
		return this;
	}

	public MailboxEnvironmentSetupHelper withUserHttpsPort(int userHttpsPort) {
		this.userHttpsPort = userHttpsPort;
		return this;
	}

	public MailboxEnvironmentSetupHelper withHooks(MailboxServerHooks hooks) {
		this.hooks = hooks;
		return this;
	}

	public MailboxEnvironmentSetupHelper withInternalApiPort(int internalApiPort) {
		this.internalApiPort = internalApiPort;
		return this;
	}

	public MailboxEnvironmentSetupHelper withAuthzApiPort(int authzApiPort) {
		this.authzApiPort = authzApiPort;
		return this;
	}

	public MailboxEnvironmentSetupHelper withAdminPort(int adminPort) {
		this.adminPort = adminPort;
		return this;
	}

	public MailboxServer create() throws Exception {
		setupTestKeyStore();

		LC.ldap_port.setDefault(LDAP_PORT);
		LC.zimbra_home.setDefault(mailboxHome);
		LC.zimbra_log_directory.setDefault(mailboxHome);

		LC.zimbra_server_hostname.setDefault(APP_SERVER_NAME);
		LC.timezone_file.setDefault(timeZoneFile);
		LC.mailbox_internal_api_port.setDefault(internalApiPort);
		LC.mailbox_internal_api_bind_address.setDefault("localhost");
		LC.mailbox_authz_api_port.setDefault(authzApiPort);
		LC.mailbox_authz_api_bind_address.setDefault("localhost");
		final Db db = TestMariaDB.start(LC.zimbra_home.value() + "/build/test");

		if (sharedLdapServer == null) {
			sharedLdapServer = new Builder()
					.withLdapPort(LDAP_PORT)
					.build();
			sharedLdapServer.start();
		} else {
			// clear data between test runs
			sharedLdapServer.clear();
		}
		sharedLdapServer.initializeBasicData();
		// Clear ldap provisioning cache, else when creating domain and users throws exception on next
		// test class
		((LdapProvisioning) Provisioning.getInstance()).clearCache();

		setUpDomainAndUsers();

		final Provisioning provisioning = Provisioning.getInstance();
		provisioning
				.getServerByName(APP_SERVER_NAME)
				.modify(
						new HashMap<>(
								Map.of(
										ZAttrProvisioning.A_zimbraMailPort, String.valueOf(userHttpPort),
										ZAttrProvisioning.A_zimbraMailSSLPort, String.valueOf(userHttpsPort),
										ZAttrProvisioning.A_zimbraAdminPort, String.valueOf(adminPort),
										// Randomize MTA-auth (default 7073) and extensions (default 7072) connector
										// ports too, so concurrent test forks don't collide on these fixed defaults.
										ZAttrProvisioning.A_zimbraMtaAuthPort, String.valueOf(PortUtil.findFreePort()),
										ZAttrProvisioning.A_zimbraExtensionBindPort, String.valueOf(PortUtil.findFreePort()),
										ZAttrProvisioning.A_zimbraMailMode, "both",
										ZAttrProvisioning.A_zimbraPop3SSLServerEnabled, "FALSE",
										ZAttrProvisioning.A_zimbraImapSSLServerEnabled, "FALSE")));

		return new MailboxServerBuilder(provisioning.getConfig(), provisioning.getLocalServer(), db)
				.withDump(false)
				.withHooks(hooks)
				.create();
	}

	public static InMemoryLdapServer getLdapServer() {
		return sharedLdapServer;
	}

	public static void setupTestKeyStore() throws Exception {
		final Path keystoreRoot = Files.createTempDirectory("keystore");
		final Path keystorePath = Path.of(keystoreRoot.toAbsolutePath().toString(), "keystore");

		Security.addProvider(new BouncyCastleProvider());
		// Generate RSA Key Pair
		KeyPairGenerator keyPairGen = KeyPairGenerator.getInstance("RSA");
		keyPairGen.initialize(2048);  // key size 2048 bits
		KeyPair keyPair = keyPairGen.generateKeyPair();

		// Create a self-signed certificate using BouncyCastle
		X500Principal issuer = new X500Principal("CN=localhost");
		Date startDate = new Date();
		Calendar calendar = Calendar.getInstance();
		calendar.setTime(startDate);
		calendar.add(Calendar.YEAR, 1);
		Date endDate = calendar.getTime();

		BigInteger serial = BigInteger.valueOf(System.currentTimeMillis());

		X509v3CertificateBuilder certBuilder = new JcaX509v3CertificateBuilder(
				new X500Name(issuer.getName()), serial, startDate, endDate, new X500Name(issuer.getName()),
				keyPair.getPublic());

		final X509Certificate certificate1 = new JcaX509CertificateConverter().setProvider("BC")
				.getCertificate(certBuilder.build(new JcaContentSignerBuilder("SHA256withRSA")
						.build(keyPair.getPrivate())));

		KeyStore keyStore = KeyStore.getInstance("JKS");
		keyStore.load(null, null);

		final String keyStoreAbsolutePath = keystorePath.toAbsolutePath().toString();
		final String keyStorePassword = "test123";

		keyStore.setKeyEntry("bmc", keyPair.getPrivate(), keyStorePassword.toCharArray(),
				new java.security.cert.Certificate[]{certificate1});

		try (FileOutputStream fos = new FileOutputStream(keyStoreAbsolutePath)) {
			keyStore.store(fos, keyStorePassword.toCharArray());
		}

		LC.mailboxd_keystore.setDefault(keyStoreAbsolutePath);
		LC.mailboxd_keystore_password.setDefault(keyStorePassword);
	}

	private void setUpDomainAndUsers() throws ServiceException {
		final Provisioning provisioning = Provisioning.getInstance();
		provisioning.createServer(
				APP_SERVER_NAME,
				new HashMap<>(Map.of(ZAttrProvisioning.A_zimbraServiceEnabled, SERVICE_MAILCLIENT)));
		provisioning.createDomain(domain, new HashMap<>());
		provisioning.createAccount("test@" + domain, "password", new HashMap<>());
		provisioning.createAccount("admin@" + domain, "password", new HashMap<>() {{
			put(ZAttrProvisioning.A_zimbraIsAdminAccount, "TRUE");
		}});
	}
}
