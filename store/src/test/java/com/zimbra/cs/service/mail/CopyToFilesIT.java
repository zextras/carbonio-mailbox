package com.zimbra.cs.service.mail;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockserver.integration.ClientAndServer.startClientAndServer;
import static org.mockserver.model.HttpRequest.request;

import com.zextras.carbonio.files.sdk.FilesInternalClient;
import com.zextras.mailbox.MailboxTestSuite;
import com.zextras.mailbox.util.AccountAction;
import com.zextras.mailbox.util.MailMessageBuilder;
import com.zimbra.common.account.Key;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.Element;
import com.zimbra.common.soap.SoapProtocol;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.ACLUtil;
import com.zimbra.cs.account.accesscontrol.GranteeType;
import com.zimbra.cs.account.accesscontrol.Right;
import com.zimbra.cs.account.accesscontrol.RightManager;
import com.zimbra.cs.account.accesscontrol.RightModifier;
import com.zimbra.cs.account.accesscontrol.ZimbraACE;
import com.zimbra.cs.mailbox.ACL;
import com.zimbra.cs.mailbox.Folder;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxFolders;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.cs.mime.ParsedMessage;
import com.zimbra.cs.service.AttachmentService;
import com.zimbra.cs.service.AuthProvider;
import com.zimbra.cs.service.MailboxAttachmentService;
import com.zimbra.soap.JaxbUtil;
import com.zimbra.soap.SoapEngine;
import com.zimbra.soap.ZimbraSoapContext;
import com.zimbra.soap.account.message.AuthRequest;
import com.zimbra.soap.mail.message.CopyToFilesRequest;
import com.zimbra.soap.mail.message.CopyToFilesResponse;
import io.vavr.control.Try;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import javax.mail.internet.MimePart;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.model.HttpResponse;

class CopyToFilesIT extends MailboxTestSuite {

  private static final String FILES_SERVER_URL = "http://127.0.0.1:20002";
  private static ClientAndServer filesServer;
  private AttachmentService mockAttachmentService;

  @BeforeAll
  static void setupAll() {
    filesServer = startClientAndServer(20002);
  }

  @AfterAll
  static void tearDownAll() {
    filesServer.stop();
  }

  @BeforeEach
  void setUp() {
    filesServer.reset();
    mockAttachmentService = mock(AttachmentService.class);
  }

  private static Stream<Arguments> getAttachmentToUpload() {
    return Stream.of(
        Arguments.of("test-save-to-files.txt"), Arguments.of("test-save-to-files.jpg"));
  }

  private static Stream<Arguments> getWrongMidInput() {
    return Stream.of(Arguments.of("AAAA"), Arguments.of(UUID.randomUUID() + ":" + "Hello"));
  }

  private static CopyToFiles copyToFiles(
      AttachmentService attachmentService, FilesInternalClient filesInternalClient) {
    return new CopyToFiles(new FilesCopyHandlerImpl(attachmentService, filesInternalClient));
  }

  /**
   * Sets up a shared mailbox scenario: creates a shared account and a delegated account with sendAs
   * rights and rwidx folder access.
   */
  private record SharedMailboxAccounts(Account sharedAccount, Account delegatedAccount) {}

  private SharedMailboxAccounts createSharedMailboxAccounts() throws Exception {
    Account sharedAccount = createAccount().create();
    Account delegatedAccount = createAccount().create();
    // Grant sendAs to delegated@
    final Set<ZimbraACE> aces =
        new HashSet<>() {
          {
            add(
                new ZimbraACE(
                    delegatedAccount.getId(),
                    GranteeType.GT_USER,
                    RightManager.getInstance().getRight(Right.RT_sendAs),
                    RightModifier.RM_CAN_DELEGATE,
                    null));
          }
        };
    ACLUtil.grantRight(Provisioning.getInstance(), sharedAccount, aces);
    // Grant shared@ root folder access to delegated@
    final short rwidx = ACL.stringToRights("rwidx");
    final Mailbox sharedAcctMailbox =
        MailboxManager.getInstance().getMailboxByAccount(sharedAccount);
    final Folder rootSharedAcctFolder = new MailboxFolders(sharedAcctMailbox).getFolderByPath(null, "/");
    new MailboxFolders(sharedAcctMailbox).grantAccess(
        null,
        rootSharedAcctFolder.getFolderId(),
        delegatedAccount.getId(),
        ACL.GRANTEE_AUTHUSER,
        rwidx,
        null);
    return new SharedMailboxAccounts(sharedAccount, delegatedAccount);
  }

  @ParameterizedTest
  @MethodSource("getAttachmentToUpload")
  void shouldReturnNodeIdWhenUploadingAttachment(String attachment) throws Exception {
    Account testAccount = createAccount().create();
    final String email = testAccount.getName();
    Account acct = Provisioning.getInstance().get(Key.AccountBy.name, email);
    final Message message = this.createDraftWithFileAttachment(email, attachment);
    filesServer
        .when(
            request().withMethod("POST").withPath("/internal/accounts/" + acct.getId() + "/upload"))
        .respond(HttpResponse.response("{\"nodeId\":\"1000\",\"version\":1}").withStatusCode(200));
    // prepare request
    Map<String, Object> context = new HashMap<String, Object>();
    ZimbraSoapContext zsc =
        new ZimbraSoapContext(
            AuthProvider.getAuthToken(acct),
            acct.getId(),
            SoapProtocol.Soap12,
            SoapProtocol.Soap12);
    context.put(SoapEngine.ZIMBRA_CONTEXT, zsc);
    CopyToFiles copyToFiles =
        copyToFiles(new MailboxAttachmentService(), FilesInternalClient.atURL(FILES_SERVER_URL));
    CopyToFilesRequest up = new CopyToFilesRequest();
    up.setMessageId(String.valueOf(message.getId()));
    up.setPart("2");
    up.setDestinationFolderId("My folder");
    Element element = JaxbUtil.jaxbToElement(up);

    Element el = copyToFiles.handle(element, context);
    CopyToFilesResponse response = zsc.elementToJaxb(el);
    assertEquals("1000", response.getNodeId());
  }

  @ParameterizedTest
  @MethodSource("getAttachmentToUpload")
  void shouldReturnNodeIdWhenUploadingSharedMailboxAttachment(String attachment) throws Exception {
    SharedMailboxAccounts accounts = createSharedMailboxAccounts();
    // Upload goes to the delegated (authenticated) account's Files space
    filesServer
        .when(
            request()
                .withMethod("POST")
                .withPath("/internal/accounts/" + accounts.delegatedAccount().getId() + "/upload"))
        .respond(HttpResponse.response("{\"nodeId\":\"1000\",\"version\":1}").withStatusCode(200));
    final String sharedEmail = accounts.sharedAccount().getName();
    final Message draftWithFileAttachment =
        this.createDraftWithFileAttachment(sharedEmail, attachment);
    // prepare request
    String sharedAcctUUID = Provisioning.getInstance().get(Key.AccountBy.name, sharedEmail).getId();
    Map<String, Object> context = new HashMap<String, Object>();
    ZimbraSoapContext zsc =
        new ZimbraSoapContext(
            AuthProvider.getAuthToken(accounts.delegatedAccount()),
            accounts.delegatedAccount().getId(),
            SoapProtocol.Soap12,
            SoapProtocol.Soap12);
    context.put(SoapEngine.ZIMBRA_CONTEXT, zsc);
    CopyToFiles copyToFiles =
        copyToFiles(new MailboxAttachmentService(), FilesInternalClient.atURL(FILES_SERVER_URL));
    CopyToFilesRequest up = new CopyToFilesRequest();
    up.setMessageId(sharedAcctUUID + ":" + draftWithFileAttachment.getId());
    up.setPart("2");
    up.setDestinationFolderId("FOLDER_1");
    Element element = JaxbUtil.jaxbToElement(up);
    Element el = copyToFiles.handle(element, context);
    final CopyToFilesResponse response = zsc.elementToJaxb(el);
    assertEquals("1000", response.getNodeId());
  }

  @Test
  void shouldSendBaseContentTypeToFilesWhenAttachmentContentTypeHeaderIsFolded() throws Exception {
    Account account = createAccount().create();
    String uploadPath = "/internal/accounts/" + account.getId() + "/upload";
    filesServer
        .when(request().withMethod("POST").withPath(uploadPath))
        .respond(HttpResponse.response("{\"nodeId\":\"1000\",\"version\":1}").withStatusCode(200));
    // The long filename exceeds JavaMail's 76-character threshold, folding the header onto
    // a continuation line separated by CRLF followed by whitespace (valid in MIME, not HTTP).
    String longFileName = "Quarterly_sales_report_northern_region_2026_final.pdf";
    Message message = createDraftWithAttachment(account, longFileName, "application/pdf");
    CopyToFilesRequest up = new CopyToFilesRequest();
    up.setMessageId(String.valueOf(message.getId()));
    up.setPart("2");
    CopyToFiles copyToFiles =
        copyToFiles(new MailboxAttachmentService(), FilesInternalClient.atURL(FILES_SERVER_URL));

    Element el =
        copyToFiles.handle(JaxbUtil.jaxbToElement(up), this.getRequestContext(account.getName()));

    CopyToFilesResponse response = JaxbUtil.elementToJaxb(el);
    assertEquals("1000", response.getNodeId());
    filesServer.verify(
        request()
            .withMethod("POST")
            .withPath(uploadPath)
            .withHeader("Content-Type", "application/pdf"));
  }

  @Test
  void shouldThrowFileNotFoundWhenFileNotFound() throws Exception {
    Account testAccount = createAccount().create();
    final Map<String, Object> context = this.getRequestContext(testAccount.getName());
    // request unknown attachment -> SoapFault; Files is never reached
    CopyToFiles copyToFiles =
        copyToFiles(new MailboxAttachmentService(), FilesInternalClient.atURL(FILES_SERVER_URL));
    CopyToFilesRequest up = new CopyToFilesRequest();
    up.setMessageId("1");
    up.setPart("2");
    Element element = JaxbUtil.jaxbToElement(up);
    final ServiceException receivedException =
        assertThrows(ServiceException.class, () -> copyToFiles.handle(element, context));
    assertEquals("Attachment 1:2 not found.", receivedException.getMessage());
  }

  @Test
  void shouldThrowServiceExceptionWhenFilesClientReturnsFailure() throws Exception {
    Account testAccount = createAccount().create();
    final Map<String, Object> context = this.getRequestContext(testAccount.getName());
    MimePart mockAttachment = mock(MimePart.class);
    when(mockAttachment.getFileName()).thenReturn("My_file.csv");
    when(mockAttachment.getContentType()).thenReturn("text/csv");
    when(mockAttachment.getInputStream())
        .thenAnswer(
            invocation ->
                new ByteArrayInputStream("Hi, how, are, ye, ?".getBytes(StandardCharsets.UTF_8)));
    when(mockAttachmentService.getAttachment(anyString(), any(), anyInt(), anyString()))
        .thenReturn(Try.success(mockAttachment));
    // configure Files to return 500 → FilesInternalClientException → mapped to Files upload failed
    filesServer
        .when(request().withMethod("POST"))
        .respond(HttpResponse.response().withStatusCode(500));
    CopyToFiles copyToFiles =
        copyToFiles(mockAttachmentService, FilesInternalClient.atURL(FILES_SERVER_URL));
    CopyToFilesRequest up = new CopyToFilesRequest();
    up.setMessageId("1");
    up.setPart("2");
    Element element = JaxbUtil.jaxbToElement(up);
    final ServiceException receivedException =
        assertThrows(ServiceException.class, () -> copyToFiles.handle(element, context));
    assertEquals("system failure: Files upload failed", receivedException.getMessage());
  }

  @Test
  void shouldThrowServiceExceptionWhenFilesReturnsNullNodeId() throws Exception {
    Account testAccount = createAccount().create();
    final Map<String, Object> context = this.getRequestContext(testAccount.getName());
    MimePart mockUpload = mock(MimePart.class);
    when(mockUpload.getFileName()).thenReturn("My_file.csv");
    when(mockUpload.getContentType()).thenReturn("text/csv");
    // fresh stream per call: size probing consumes one, the upload supplier reads another
    when(mockUpload.getInputStream())
        .thenAnswer(
            invocation ->
                new ByteArrayInputStream("Hi, how, are, ye, ?".getBytes(StandardCharsets.UTF_8)));
    when(mockAttachmentService.getAttachment(anyString(), any(), anyInt(), anyString()))
        .thenReturn(Try.success(mockUpload));
    // respond with empty JSON body so readNodeId() returns null → NOT_FOUND
    filesServer
        .when(request().withMethod("POST"))
        .respond(HttpResponse.response("{}").withStatusCode(200));
    CopyToFiles copyToFiles =
        copyToFiles(mockAttachmentService, FilesInternalClient.atURL(FILES_SERVER_URL));
    CopyToFilesRequest up = new CopyToFilesRequest();
    up.setMessageId("123");
    up.setPart("2");
    Element element = JaxbUtil.jaxbToElement(up);
    final ServiceException receivedException =
        assertThrows(ServiceException.class, () -> copyToFiles.handle(element, context));
    assertEquals(
        "system failure: got null response from Files server.", receivedException.getMessage());
  }

  @ParameterizedTest
  @MethodSource("getWrongMidInput")
  void shouldThrowMidMustBeAnIntegerWhenMidNotInteger() throws Exception {
    Account testAccount = createAccount().create();
    final Map<String, Object> context = this.getRequestContext(testAccount.getName());
    CopyToFiles copyToFiles =
        copyToFiles(mockAttachmentService, FilesInternalClient.atURL(FILES_SERVER_URL));
    CopyToFilesRequest up = new CopyToFilesRequest();
    up.setMessageId("AAAA");
    up.setPart("2");
    Element element = JaxbUtil.jaxbToElement(up);
    ServiceException receivedException =
        assertThrows(ServiceException.class, () -> copyToFiles.handle(element, context));
    assertEquals("parse error: mid must be an integer.", receivedException.getMessage());
  }

  @Test
  void shouldThrowInternalErrorWhenGetAuthTokenFails() throws Exception {
    // prepare request
    ZimbraSoapContext zsc = mock(ZimbraSoapContext.class);
    Map<String, Object> context = new HashMap<String, Object>();
    context.put(SoapEngine.ZIMBRA_CONTEXT, zsc);
    when(zsc.getAuthToken()).thenThrow(new RuntimeException("Ooops, cannot get token."));
    CopyToFilesRequest up = new CopyToFilesRequest();
    up.setMessageId("123");
    up.setPart("Whatever you want");
    up.setDestinationFolderId("FOLDER_1");
    Element element = JaxbUtil.jaxbToElement(up);
    final ServiceException receivedException =
        assertThrows(
            ServiceException.class,
            () ->
                copyToFiles(mockAttachmentService, FilesInternalClient.atURL(FILES_SERVER_URL))
                    .handle(element, context));
    assertEquals("system failure: internal error", receivedException.getMessage());
  }

  @Test
  void shouldThrowMalformedRequestWhenMalformedRequest() throws Exception {
    Account testAccount = createAccount().create();
    final Map<String, Object> context = this.getRequestContext(testAccount.getName());
    AuthRequest request = new AuthRequest();
    Element element = JaxbUtil.jaxbToElement(request);
    ServiceException receivedException =
        assertThrows(
            ServiceException.class,
            () ->
                copyToFiles(mockAttachmentService, FilesInternalClient.atURL(FILES_SERVER_URL))
                    .handle(element, context));
    assertEquals("parse error: Malformed request.", receivedException.getMessage());
  }

  private Message createDraftWithFileAttachment(String sender, String attachment) throws Exception {
    Account acct = Provisioning.getInstance().get(Key.AccountBy.name, sender);

    final ParsedMessage message =
        new MailMessageBuilder()
            .from(acct.getName())
            .addRecipient(acct.getName())
            .subject("Test email")
            .body("Hello there")
            .addAttachmentFromResources("/" + attachment)
            .build();

    return AccountAction.Factory.getDefault().forAccount(acct).saveDraft(message);
  }

  private Message createDraftWithAttachment(Account account, String fileName, String contentType)
      throws Exception {
    final ParsedMessage message =
        new MailMessageBuilder()
            .from(account.getName())
            .addRecipient(account.getName())
            .subject("Test email")
            .body("Hello there")
            .addAttachment("attachment content", fileName, contentType)
            .build();

    return AccountAction.Factory.getDefault().forAccount(account).saveDraft(message);
  }

  private Map<String, Object> getRequestContext(String email) throws Exception {
    Account acct = Provisioning.getInstance().get(Key.AccountBy.name, email);
    return new HashMap<String, Object>() {
      {
        put(
            SoapEngine.ZIMBRA_CONTEXT,
            new ZimbraSoapContext(
                AuthProvider.getAuthToken(acct),
                acct.getId(),
                SoapProtocol.Soap12,
                SoapProtocol.Soap12));
      }
    };
  }
}
