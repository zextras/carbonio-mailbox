// SPDX-FileCopyrightText: 2014 Zimbra, Inc.
package com.zimbra.cs.service;

import static com.zimbra.common.util.ZimbraCookie.COOKIE_ZM_AUTH_TOKEN;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.Maps;
import com.zextras.mailbox.MailboxTestSuite;
import com.zimbra.common.mime.ContentDisposition;
import com.zimbra.common.mime.MimeConstants;
import com.zimbra.common.soap.Element;
import com.zimbra.common.soap.Element.JSONElement;
import com.zimbra.common.soap.MailConstants;
import com.zimbra.common.soap.SoapProtocol;
import com.zimbra.common.util.L10nUtil;
import com.zimbra.common.zmime.ZMimeBodyPart;
import com.zimbra.common.zmime.ZMimeMultipart;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.mailbox.MailItem.Type;
import com.zimbra.cs.mailbox.MailboxItems;
import com.zimbra.cs.mailbox.MailboxMail;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.MailboxTest;
import com.zimbra.cs.mailbox.MailboxTestUtil;
import com.zimbra.cs.mime.Mime;
import com.zimbra.cs.mime.ParsedMessage;
import com.zimbra.cs.service.mail.CreateAppointment;
import com.zimbra.cs.servlet.ZimbraServlet;
import com.zimbra.cs.util.JMSession;
import com.zimbra.soap.SoapEngine;
import com.zimbra.soap.ZimbraSoapContext;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import javax.activation.DataHandler;
import javax.activation.DataSource;
import javax.mail.MessagingException;
import javax.mail.Part;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;
import javax.mail.util.ByteArrayDataSource;
import javax.servlet.ServletOutputStream;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.cookie.BasicCookieStore;
import org.apache.hc.client5.http.cookie.CookieStore;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.io.entity.FileEntity;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.cookie.BasicClientCookie;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.ee8.servlet.ServletContextHandler;
import org.eclipse.jetty.ee8.servlet.ServletHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * @author zimbra
 */
class UserServletTest extends MailboxTestSuite {

	private final String serverHost = "127.0.0.1";
	private Account testAccount;
	private Server server;

	@BeforeAll
	static void setup() throws Exception {
		Provisioning.getInstance().createDomain("zimbra.com", Maps.newHashMap());
	}

	@BeforeEach
	public void setUp() throws Exception {
		server = new Server();
		final ServletHolder servletHolder = new ServletHolder(UserServlet.class);
		final ServletContextHandler servletContextHandler = new ServletContextHandler();
		servletContextHandler.addServlet(servletHolder, "/*");
		server.setHandler(servletContextHandler.getCoreContextHandler());
		final ServerConnector serverConnector = new ServerConnector(server);
		serverConnector.setHost(serverHost);
		server.setConnectors(new ServerConnector[]{serverConnector});
		server.start();
		testAccount = createAccount().create();
	}

	@AfterEach
	public void tearDown() throws Exception {
		server.stop();
	}

	/**
	 * Test method for
	 * {@link com.zimbra.cs.service.UserServlet#doGet(javax.servlet.http.HttpServletRequest,
	 * javax.servlet.http.HttpServletResponse)}.
	 */
	@Test
	void testDoGet() throws Exception {
		// TODO: refactor to API tests, avoid mocking http layer and requests
		try(var mockedStatic = mockStatic(L10nUtil.class)) {
			HttpServletRequest request = mock(HttpServletRequest.class);
			MockHttpServletResponse response = new MockHttpServletResponse();
			UserServlet userServlet = new UserServlet();
			spy(ZimbraServlet.class);
			spy(UserServlet.class);
			when(request.getPathInfo()).thenReturn("/testbug3948@zimbra.com");
			when(request.getRequestURI()).thenReturn("service/home/");
			when(request.getParameter("auth")).thenReturn("basic");
			when(request.getParameter("loc")).thenReturn("en_US");
			when(request.getHeader("Authorization")).thenReturn("Basic dGVzdDM0ODg6dGVzdDEyMw==");
			when(request.getQueryString()).thenReturn("auth=basic&view=text&id=261");
			when(request.getRequestURL()).thenReturn(new StringBuffer("http://localhost/service/home/"));

			userServlet.doGet(request, response);
			assertEquals(401, response.getStatus());
		}

	}

	/**
	 * Make a Calendar call to {@link UserServlet} endpoint using {@link #testAccount}
	 **/
	private ClassicHttpResponse defaultUserCalendarRequest() throws Exception {
		return getUserServletRequest(server.getURI().toString() + "~/Calendar.json?auth=co");
	}

	private ClassicHttpResponse getUserServletRequest(String userServletEndpoint) throws Exception {
		final AuthToken authToken = AuthProvider.getAuthToken(testAccount);
		final CookieStore cookieStore = new BasicCookieStore();
		final BasicClientCookie cookie =
				new BasicClientCookie(COOKIE_ZM_AUTH_TOKEN, authToken.getEncoded());
		cookie.setDomain(serverHost);
		cookie.setPath("/");
		cookieStore.addCookie(cookie);
		try (CloseableHttpClient client =
				HttpClientBuilder.create().setDefaultCookieStore(cookieStore).build()) {
			final HttpGet httpGet = new HttpGet("/");
			httpGet.setUri(URI.create(userServletEndpoint));
			return client.execute(httpGet);
		}
	}

	@SuppressWarnings({"UnusedReturnValue", "SameParameterValue"})
	private ClassicHttpResponse postUserServletRequest(String userServletEndpoint, String fileToUpload)
			throws Exception {
		final AuthToken authToken = AuthProvider.getAuthToken(testAccount);
		final CookieStore cookieStore = new BasicCookieStore();
		final BasicClientCookie cookie =
				new BasicClientCookie(COOKIE_ZM_AUTH_TOKEN, authToken.getEncoded());
		cookie.setDomain(serverHost);
		cookie.setPath("/");
		cookieStore.addCookie(cookie);
		try (CloseableHttpClient client =
				HttpClientBuilder.create().setDefaultCookieStore(cookieStore).build()) {
			final HttpPost httpPost = new HttpPost("/");
			httpPost.setEntity(
					new FileEntity(
							new File(
									Objects.requireNonNull(this.getClass().getResource(fileToUpload)).getFile()), (org.apache.hc.core5.http.ContentType) null));
			httpPost.setUri(URI.create(userServletEndpoint));
			return client.execute(httpPost);
		}
	}

	/**
	 * Adds an appointment for {@link #testAccount}
	 */
	private void createDefaultCalendarAppointmentForTestUser() throws Exception {
		final AuthToken authToken = AuthProvider.getAuthToken(testAccount);
		Map<String, Object> context = new HashMap<>();
		ZimbraSoapContext zsc =
				new ZimbraSoapContext(
						authToken, testAccount.getId(), SoapProtocol.Soap12, SoapProtocol.Soap12);
		context.put(SoapEngine.ZIMBRA_CONTEXT, zsc);
		final Element createAppointmentElement =
				Element.parseJSON(
						new String(
								Objects.requireNonNull(
												this.getClass().getResourceAsStream("SampleAppointmentRequest.json"))
										.readAllBytes()),
						MailConstants.CREATE_APPOINTMENT_REQUEST,
						JSONElement.mFactory);
		final CreateAppointment createAppointment = new CreateAppointment();
		createAppointment.setResponseQName(MailConstants.CREATE_APPOINTMENT_RESPONSE);
		createAppointment.handle(createAppointmentElement, context);
	}

	@Test
	@DisplayName("User has no appointments, UserServlet should return an empty JSON.")
	void shouldReturnEmptyJsonIfUserHasNoItemsInCalendar() throws Exception {
		final ClassicHttpResponse httpCalendarResponse = this.defaultUserCalendarRequest();
		assertEquals(HttpStatus.SC_OK, httpCalendarResponse.getCode());
		final String calendarResponse =
				new String(httpCalendarResponse.getEntity().getContent().readAllBytes());
		assertEquals("{}", calendarResponse);
	}

	@Test
	@DisplayName("User has 2 appointments, UserServlet should return a JSON with 2 appointments.")
	void shouldNotReturnEmptyJsonIfUserHasAppointments() throws Exception {
		this.createDefaultCalendarAppointmentForTestUser();
		this.createDefaultCalendarAppointmentForTestUser();

		final ClassicHttpResponse httpUserServletCalResponse = this.defaultUserCalendarRequest();
		assertEquals(
				HttpStatus.SC_OK, httpUserServletCalResponse.getCode());

		final String calendarResponse =
				new String(httpUserServletCalResponse.getEntity().getContent().readAllBytes());

		Assertions.assertNotEquals("{}", calendarResponse);
		final CalendarJson calendarResponseMap =
				new ObjectMapper().readValue(calendarResponse, CalendarJson.class);
		assertEquals(2, calendarResponseMap.getAppt().size());
	}

	@Test
	@DisplayName("Upload .zip calendar, check calendar is not empty and contains 1 calendar")
	void shouldUploadZippedCalendarsToUserServlet() throws Exception {
		this.postUserServletRequest(
				server.getURI().toString() + "~/calendar?auth=co&fmt=zip", "UploadCalendar.zip");

		final ClassicHttpResponse getCalendarsResponse = this.defaultUserCalendarRequest();
		assertEquals(HttpStatus.SC_OK, getCalendarsResponse.getCode());
		final String calendarResponse =
				new String(getCalendarsResponse.getEntity().getContent().readAllBytes());
		Assertions.assertNotEquals("{}", calendarResponse);
		final CalendarJson calendarResponseMap =
				new ObjectMapper().readValue(calendarResponse, CalendarJson.class);

		assertEquals(1, calendarResponseMap.getAppt().size());
	}

	@Test
	void shouldExportFolderAsTgzWhenExportFolderFeatureEnabled() throws Exception {
		addMessageToTestAccountInbox();

		final ClassicHttpResponse response =
				getUserServletRequest(server.getURI().toString() + "~/Inbox?auth=co&fmt=tgz");

		assertEquals(HttpStatus.SC_OK, response.getCode());
	}

	@ParameterizedTest
	@ValueSource(strings = {"html", "freebusy"})
	void shouldRejectFormatsOfTheRemovedWebClient(String format) throws Exception {
		final ClassicHttpResponse response =
				getUserServletRequest(server.getURI().toString() + "~/Calendar?auth=co&fmt=" + format);

		assertEquals(HttpStatus.SC_NOT_IMPLEMENTED, response.getCode());
	}

	@Test
	void shouldServeIcalendarFreeBusy() throws Exception {
		final ClassicHttpResponse response =
				getUserServletRequest(server.getURI().toString() + "~/Calendar?auth=co&fmt=ifb");

		assertEquals(HttpStatus.SC_OK, response.getCode());
	}

	@Test
	void shouldRejectFolderExportWhenExportFolderFeatureDisabled() throws Exception {
		addMessageToTestAccountInbox();
		testAccount.setFeatureExportFolderEnabled(false);

		final ClassicHttpResponse response =
				getUserServletRequest(server.getURI().toString() + "~/Inbox?auth=co&fmt=tgz");

		assertEquals(HttpStatus.SC_FORBIDDEN, response.getCode());
		final String body = new String(response.getEntity().getContent().readAllBytes());
		assertTrue(body.contains("export folder feature is disabled"));
	}

	@Test
	void shouldRejectArchiveImportWhenImportFolderFeatureDisabled() throws Exception {
		testAccount.setFeatureImportFolderEnabled(false);

		final ClassicHttpResponse response =
				postUserServletRequest(
						server.getURI().toString() + "~/calendar?auth=co&fmt=zip", "UploadCalendar.zip");

		assertEquals(HttpStatus.SC_FORBIDDEN, response.getCode());

		final ClassicHttpResponse getCalendarsResponse = this.defaultUserCalendarRequest();
		final String calendarResponse =
				new String(getCalendarsResponse.getEntity().getContent().readAllBytes());
		assertEquals("{}", calendarResponse);
	}

	private void addMessageToTestAccountInbox() throws Exception {
		var testAccountMailbox = MailboxManager.getInstance().getMailboxByAccount(testAccount);
		new MailboxMail(testAccountMailbox).addMessage(null,
				MailboxTestUtil.generateMessageWithAttachment("message to export"),
				MailboxTest.STANDARD_DELIVERY_OPTIONS, null);
	}

	@Test
	void should_return404_when_asked_attachment_does_not_exits() throws Exception {
		var testAccountMailbox = MailboxManager.getInstance().getMailboxByAccount(testAccount);

		// add message
		var textAttachmentMsgId = new MailboxMail(testAccountMailbox).addMessage(null,
				MailboxTestUtil.generateMessageWithAttachment("find text attachment"),
				MailboxTest.STANDARD_DELIVERY_OPTIONS, null).getId();

		var part1TextAttachmentHttpResponse = getUserServletRequest(server.getURI()
				.toString() + "~/?auth=co&id=" + textAttachmentMsgId + "&part=1");
		assertEquals(HttpStatus.SC_OK, part1TextAttachmentHttpResponse.getCode());

		// delete message
		new MailboxItems(testAccountMailbox).delete(null, textAttachmentMsgId, Type.MESSAGE);
		var httpResponse = getUserServletRequest(
				server.getURI().toString() + "~/?auth=co&id=" + textAttachmentMsgId + "&part=1");

		assertEquals(HttpStatus.SC_NOT_FOUND, httpResponse.getCode());
	}

	@Test
	void should_return_attachment_when_asked() throws Exception {
		var testAccountMailbox = MailboxManager.getInstance().getMailboxByAccount(testAccount);

		var textAttachmentMsgId = new MailboxMail(testAccountMailbox).addMessage(null,
				MailboxTestUtil.generateMessageWithAttachment("find text attachment"),
				MailboxTest.STANDARD_DELIVERY_OPTIONS, null).getId();

		var part1TextAttachmentHttpResponse = getUserServletRequest(server.getURI()
				.toString() + "~/?auth=co&id=" + textAttachmentMsgId + "&part=1");
		assertEquals(HttpStatus.SC_OK, part1TextAttachmentHttpResponse.getCode());
		assertEquals("Feeling attached.",
				new String(part1TextAttachmentHttpResponse.getEntity().getContent().readAllBytes()));
	}

	@Test
	void should_return_attachment_with_asked_disposition_type_when_asked() throws Exception {
		var testAccountMailbox = MailboxManager.getInstance().getMailboxByAccount(testAccount);

		var textAttachmentMsgId = new MailboxMail(testAccountMailbox).addMessage(null,
				MailboxTestUtil.generateMessageWithAttachment("find text attachment"),
				MailboxTest.STANDARD_DELIVERY_OPTIONS, null).getId();

		// ask disp=i i.e, inline
		var part1TextAttachmentHttpResponse = getUserServletRequest(server.getURI()
				.toString() + "~/?auth=co&id=" + textAttachmentMsgId + "&part=1&disp=i");

		assertEquals(HttpStatus.SC_OK, part1TextAttachmentHttpResponse.getCode());
		assertEquals("Feeling attached.",
				new String(part1TextAttachmentHttpResponse.getEntity().getContent().readAllBytes()));
		assertEquals("inline; filename=\"fun.txt\"",
				part1TextAttachmentHttpResponse.getFirstHeader("Content-Disposition").getValue(),
				"content-disposition should be inline when disp=i or disp=inline");

		// ask disp=a i.e, attachment
		var part1TextAttachmentHttpResponse2 = getUserServletRequest(server.getURI()
				.toString() + "~/?auth=co&id=" + textAttachmentMsgId + "&part=1&disp=a");

		assertEquals("attachment; filename=\"fun.txt\"",
				part1TextAttachmentHttpResponse2.getFirstHeader("Content-Disposition").getValue(),
				"content-disposition should be attachment when disp=a or disp=attachment");
	}

	@Test
	void should_override_content_disposition_for_scriptable_attachment_types() throws Exception {
		var testAccountMailbox = MailboxManager.getInstance().getMailboxByAccount(testAccount);

		var xmlAttachmentMsgId = new MailboxMail(testAccountMailbox).addMessage(null,
				generateMimeMessageWithXmlAttachment(),
				MailboxTest.STANDARD_DELIVERY_OPTIONS, null).getId();

		// ask disp=i i.e, inline
		var part1XmlAttachmentHttpResponse = getUserServletRequest(server.getURI()
				.toString() + "~/?auth=co&id=" + xmlAttachmentMsgId + "&part=1&disp=i");

		assertEquals(HttpStatus.SC_OK, part1XmlAttachmentHttpResponse.getCode());
		assertEquals("<root><message>Feeling attached.</message></root>",
				new String(part1XmlAttachmentHttpResponse.getEntity().getContent().readAllBytes()));
		assertEquals("attachment; filename=\"data.xml\"",
				part1XmlAttachmentHttpResponse.getFirstHeader("Content-Disposition").getValue(),
				"content-disposition should be 'attachment' for scriptable mime-types even if disp=i or disp=inline is passed");
	}

	private static ParsedMessage generateMimeMessageWithXmlAttachment() throws Exception {
		MimeMessage mm = new Mime.FixedMimeMessage(JMSession.getSession());
		mm.setHeader("From", "Vera Oliphant <oli@example.com>");
		mm.setHeader("To", "Jimmy Dean <jdean@example.com>");
		mm.setHeader("Subject", "find xml attachment");
		mm.setText("Good as gold");

		MimeMultipart multi = new ZMimeMultipart("mixed");
		ContentDisposition cdisp = new ContentDisposition(Part.ATTACHMENT);
		cdisp.setParameter("filename", "data.xml");

		ZMimeBodyPart bp = new ZMimeBodyPart();
		// MimeBodyPart.setDataHandler() invalidates Content-Type and CTE if there is any, so make sure
		// it gets called before setting Content-Type and CTE headers.
		try {
			String xmlContent = "<root><message>Feeling attached.</message></root>";
			DataSource ds = new ByteArrayDataSource(xmlContent, "text/xml");
			bp.setDataHandler(new DataHandler(ds));
		} catch (IOException e) {
			throw new MessagingException("could not generate mime part content", e);
		}
		bp.addHeader("Content-Disposition", cdisp.toString());
		bp.addHeader("Content-Type", "text/xml");
		bp.addHeader("Content-Transfer-Encoding", MimeConstants.ET_8BIT);
		multi.addBodyPart(bp);

		mm.setContent(multi);
		mm.saveChanges();

		return new ParsedMessage(mm, false);
	}

	/**
	 * DTO class for {@link UserServlet} Calendar response
	 */
	private static class CalendarJson {

		@JsonProperty("appt")
		public List<LinkedHashMap<?, ?>> appt;

		public List<LinkedHashMap<?, ?>> getAppt() {
			return appt;
		}
	}

	@SuppressWarnings("RedundantThrows")
	public static class MockHttpServletResponse implements HttpServletResponse {

		private int status = 0;
		private String msg = null;

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#flushBuffer()
		 */
		@Override
		public void flushBuffer() throws IOException {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#getBufferSize()
		 */
		@Override
		public int getBufferSize() {
			return 0;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#setBufferSize(int)
		 */
		@Override
		public void setBufferSize(int arg0) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#getCharacterEncoding()
		 */
		@Override
		public String getCharacterEncoding() {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#setCharacterEncoding(java.lang.String)
		 */
		@Override
		public void setCharacterEncoding(String arg0) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#getContentType()
		 */
		@Override
		public String getContentType() {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#setContentType(java.lang.String)
		 */
		@Override
		public void setContentType(String arg0) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#getLocale()
		 */
		@Override
		public Locale getLocale() {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#setLocale(java.util.Locale)
		 */
		@Override
		public void setLocale(Locale arg0) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#getOutputStream()
		 */
		@Override
		public ServletOutputStream getOutputStream() throws IOException {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#getWriter()
		 */
		@Override
		public PrintWriter getWriter() throws IOException {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#isCommitted()
		 */
		@Override
		public boolean isCommitted() {
			return false;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#reset()
		 */
		@Override
		public void reset() {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#resetBuffer()
		 */
		@Override
		public void resetBuffer() {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#setContentLength(int)
		 */
		@Override
		public void setContentLength(int arg0) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.ServletResponse#setContentLengthLong(long)
		 */
		@Override
		public void setContentLengthLong(long arg0) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#addCookie(javax.servlet.http.Cookie)
		 */
		@Override
		public void addCookie(Cookie arg0) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#addDateHeader(java.lang.String, long)
		 */
		@Override
		public void addDateHeader(String arg0, long arg1) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#addHeader(java.lang.String, java.lang.String)
		 */
		@Override
		public void addHeader(String arg0, String arg1) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#addIntHeader(java.lang.String, int)
		 */
		@Override
		public void addIntHeader(String arg0, int arg1) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#containsHeader(java.lang.String)
		 */
		@Override
		public boolean containsHeader(String arg0) {
			return false;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#encodeRedirectURL(java.lang.String)
		 */
		@Override
		public String encodeRedirectURL(String arg0) {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#encodeRedirectUrl(java.lang.String)
		 */
		@Override
		public String encodeRedirectUrl(String arg0) {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#encodeURL(java.lang.String)
		 */
		@Override
		public String encodeURL(String arg0) {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#encodeUrl(java.lang.String)
		 */
		@Override
		public String encodeUrl(String arg0) {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#getHeader(java.lang.String)
		 */
		@Override
		public String getHeader(String arg0) {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#getHeaderNames()
		 */
		@Override
		public Collection<String> getHeaderNames() {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#getHeaders(java.lang.String)
		 */
		@Override
		public Collection<String> getHeaders(String arg0) {
			return null;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#getStatus()
		 */
		@Override
		public int getStatus() {
			return status;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#setStatus(int)
		 */
		@Override
		public void setStatus(int arg0) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#sendError(int)
		 */
		@Override
		public void sendError(int arg0) throws IOException {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#sendError(int, java.lang.String)
		 */
		@Override
		public void sendError(int status, String msg) throws IOException {
			this.status = status;
			this.msg = msg;
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#sendRedirect(java.lang.String)
		 */
		@Override
		public void sendRedirect(String arg0) throws IOException {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#setDateHeader(java.lang.String, long)
		 */
		@Override
		public void setDateHeader(String arg0, long arg1) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#setHeader(java.lang.String, java.lang.String)
		 */
		@Override
		public void setHeader(String arg0, String arg1) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#setIntHeader(java.lang.String, int)
		 */
		@Override
		public void setIntHeader(String arg0, int arg1) {
			// No implementation required
		}

		/* (non-Javadoc)
		 * @see javax.servlet.http.HttpServletResponse#setStatus(int, java.lang.String)
		 */
		@Override
		public void setStatus(int arg0, String arg1) {
			// No implementation required
		}

		public String getMsg() {
			return msg;
		}
	}
}
