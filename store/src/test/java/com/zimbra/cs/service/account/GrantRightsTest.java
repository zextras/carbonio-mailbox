/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package com.zimbra.cs.service.account;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.mailbox.acl.ExistingAces;
import com.zextras.mailbox.soap.SoapTestSuite;
import com.zextras.mailbox.util.SoapClient.SoapResponse;
import com.zimbra.common.account.Key.AccountBy;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.DistributionList;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.TargetType.SoapTargetType;
import com.zimbra.cs.account.accesscontrol.generated.RightConsts;
import com.zimbra.soap.account.message.DistributionListActionRequest;
import com.zimbra.soap.account.message.GrantRightsRequest;
import com.zimbra.soap.account.message.RevokeRightsRequest;
import com.zimbra.soap.account.type.AccountACEInfo;
import com.zimbra.soap.account.type.DistributionListAction;
import com.zimbra.soap.account.type.DistributionListAction.Operation;
import com.zimbra.soap.account.type.DistributionListGranteeSelector;
import com.zimbra.soap.account.type.DistributionListRightSpec;
import com.zimbra.soap.admin.message.GrantRightRequest;
import com.zimbra.soap.admin.message.RevokeRightRequest;
import com.zimbra.soap.admin.type.EffectiveRightsTargetSelector;
import com.zimbra.soap.admin.type.GranteeSelector;
import com.zimbra.soap.admin.type.GranteeSelector.GranteeBy;
import com.zimbra.soap.admin.type.RightModifierInfo;
import com.zimbra.soap.mail.message.GetFolderRequest;
import com.zimbra.soap.type.DistributionListBy;
import com.zimbra.soap.type.DistributionListGranteeBy;
import com.zimbra.soap.type.DistributionListSelector;
import com.zimbra.soap.type.GranteeType;
import com.zimbra.soap.type.TargetBy;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("api")
class GrantRightsTest extends SoapTestSuite {

  private Account owner;
  private Account grantee;
  private Account admin;

  @BeforeEach
  void setUp() throws Exception {
    owner = createAccount().create();
    grantee = createAccount().create();
    admin = createAccount().asGlobalAdmin().create();
  }

  @ParameterizedTest
  @EnumSource(GranteeType.class)
  void userCannotGrantLoginAs(GranteeType granteeType) throws Exception {
    grantByUser(ace(RightConsts.RT_sendAs));

    final var response = grantByUser(ace(granteeType, RightConsts.RT_loginAs));

    assertPermissionDenied(response);
    assertEquals(Set.of(storedAce(RightConsts.RT_sendAs)), storedAces());
  }

  @ParameterizedTest
  @EnumSource(GranteeType.class)
  void userCannotDenyLoginAs(GranteeType granteeType) throws Exception {
    final var response = grantByUser(denied(ace(granteeType, RightConsts.RT_loginAs)));

    assertPermissionDenied(response);
    assertEquals(Set.of(), storedAces());
  }

  @ParameterizedTest
  @EnumSource(GranteeType.class)
  void userCannotRevokeLoginAs(GranteeType granteeType) throws Exception {
    ExistingAces.add(owner, storedAce(RightConsts.RT_loginAs));

    final var response = revokeByUser(ace(granteeType, RightConsts.RT_loginAs));

    assertPermissionDenied(response);
    assertEquals(Set.of(storedAce(RightConsts.RT_loginAs)), storedAces());
  }

  @Test
  void requestWithLoginAsStoresNoneOfItsRights() throws Exception {
    final var response = grantByUser(ace(RightConsts.RT_sendAs), ace(RightConsts.RT_loginAs));

    assertPermissionDenied(response);
    assertEquals(Set.of(), storedAces());
  }

  @Test
  void requestWithLoginAsRevokesNoneOfItsRights() throws Exception {
    grantByUser(ace(RightConsts.RT_sendAs));

    final var response = revokeByUser(ace(RightConsts.RT_sendAs), ace(RightConsts.RT_loginAs));

    assertPermissionDenied(response);
    assertEquals(Set.of(storedAce(RightConsts.RT_sendAs)), storedAces());
  }

  @Test
  void accountWithLoginAsCannotGrantItOnTheOwnerMailbox() throws Exception {
    ExistingAces.add(owner, storedAce(RightConsts.RT_loginAs));

    final var response = grantOnOwner(grantee, denied(ace(GranteeType.all, RightConsts.RT_loginAs)));

    assertPermissionDenied(response);
    assertEquals(Set.of(storedAce(RightConsts.RT_loginAs)), storedAces());
  }

  @Test
  void adminCannotGrantLoginAsThroughTheAccountService() throws Exception {
    final var response = grantOnOwner(admin, ace(RightConsts.RT_loginAs));

    assertPermissionDenied(response);
    assertEquals(Set.of(), storedAces());
  }

  @Test
  void distributionListOwnerCannotGrantLoginAsOnTheList() throws Exception {
    final var list = createDistributionListOwnedBy(owner);
    final var rightSpec = new DistributionListRightSpec(RightConsts.RT_loginAs);
    rightSpec.addGrantee(
        new DistributionListGranteeSelector(
            GranteeType.usr, DistributionListGranteeBy.name, grantee.getName()));
    final var action = new DistributionListAction(Operation.grantRights);
    action.setRights(List.of(rightSpec));

    final var response = executeOnList(owner, list, action);

    assertEquals(HttpStatus.SC_UNPROCESSABLE_ENTITY, response.statusCode(), response.body());
    assertEquals(
        Set.of(owner.getId() + " usr " + RightConsts.RT_ownDistList),
        list.getMultiAttrSet(Provisioning.A_zimbraACE));
  }

  @ParameterizedTest
  @ValueSource(strings = {"sendAs", "sendOnBehalfOf", "viewFreeBusy", "invite"})
  void userGrantsAndRevokesOtherRights(String right) throws Exception {
    assertSuccess(grantByUser(ace(right)));
    assertEquals(Set.of(storedAce(right)), storedAces());

    assertSuccess(revokeByUser(ace(right)));
    assertEquals(Set.of(), storedAces());
  }

  @Test
  void userDeniesOtherRights() throws Exception {
    assertSuccess(grantByUser(denied(ace(RightConsts.RT_viewFreeBusy))));

    assertEquals(Set.of(storedAce("-" + RightConsts.RT_viewFreeBusy)), storedAces());
  }

  @Test
  void existingLoginAsGivesAccessUntilAdminRevokesIt() throws Exception {
    assertPermissionDenied(getOwnerFolders());

    ExistingAces.add(owner, storedAce(RightConsts.RT_loginAs));
    assertSuccess(getOwnerFolders());

    assertSuccess(revokeByAdmin(RightConsts.RT_loginAs));
    assertPermissionDenied(getOwnerFolders());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void adminCannotGrantLoginAs(boolean deny) throws Exception {
    final var response =
        grantByAdmin(ownerSelector(), new RightModifierInfo(deny, null, null, null, RightConsts.RT_loginAs));

    assertPermissionDenied(response);
    assertEquals(Set.of(), storedAces());
  }

  @Test
  void adminCannotGrantLoginAsOnADomain() throws Exception {
    final var domain =
        new EffectiveRightsTargetSelector(SoapTargetType.domain, TargetBy.name, getDefaultDomainName());

    assertPermissionDenied(grantByAdmin(domain, new RightModifierInfo(RightConsts.RT_loginAs)));
  }

  @Test
  void adminCannotGrantLoginAsOnADistributionList() throws Exception {
    final var list = createDistributionListOwnedBy(owner);
    final var target = new EffectiveRightsTargetSelector(SoapTargetType.dl, TargetBy.id, list.getId());

    assertPermissionDenied(grantByAdmin(target, new RightModifierInfo(RightConsts.RT_loginAs)));
  }

  @Test
  void adminRevokesExistingDeniedLoginAs() throws Exception {
    ExistingAces.add(owner, storedAce("-" + RightConsts.RT_loginAs));

    assertSuccess(
        getSoapClient()
            .executeSoap(
                admin,
                new RevokeRightRequest(
                    ownerSelector(),
                    granteeSelector(),
                    new RightModifierInfo(true, null, null, null, RightConsts.RT_loginAs))));
    assertEquals(Set.of(), storedAces());
  }

  @Test
  void adminGrantsAndRevokesAdminLoginAs() throws Exception {
    grantee = createAccount()
        .withAttribute(Provisioning.A_zimbraIsDelegatedAdminAccount, "TRUE")
        .create();

    assertSuccess(grantByAdmin("adminLoginAs"));
    assertEquals(Set.of(storedAce("adminLoginAs")), storedAces());
    assertSuccess(getOwnerFolders());

    assertSuccess(revokeByAdmin("adminLoginAs"));
    assertEquals(Set.of(), storedAces());
  }

  private DistributionList createDistributionListOwnedBy(Account listOwner) throws Exception {
    final var list =
        getProvisioning()
            .createDistributionList(
                UUID.randomUUID() + "@" + getDefaultDomainName(), new HashMap<>());
    final var addOwner = new DistributionListAction(Operation.addOwners);
    addOwner.setOwners(
        List.of(
            new DistributionListGranteeSelector(
                GranteeType.usr, DistributionListGranteeBy.name, listOwner.getName())));
    assertSuccess(executeOnList(admin, list, addOwner));
    return list;
  }

  private SoapResponse executeOnList(
      Account caller, DistributionList list, DistributionListAction action) throws Exception {
    return getSoapClient()
        .executeSoap(
            caller,
            new DistributionListActionRequest(
                new DistributionListSelector(DistributionListBy.id, list.getId()), action));
  }

  private AccountACEInfo ace(String right) {
    return ace(GranteeType.usr, right);
  }

  private AccountACEInfo ace(GranteeType granteeType, String right) {
    final var ace = new AccountACEInfo(granteeType, right);
    ace.setDisplayName(grantee.getName());
    return ace;
  }

  private static AccountACEInfo denied(AccountACEInfo ace) {
    ace.setDeny(true);
    return ace;
  }

  private SoapResponse grantByUser(AccountACEInfo... aces) throws Exception {
    return grantOnOwner(owner, aces);
  }

  private SoapResponse grantOnOwner(Account caller, AccountACEInfo... aces) throws Exception {
    final var request = new GrantRightsRequest();
    for (AccountACEInfo ace : aces) {
      request.addAce(ace);
    }
    return executeOnOwner(caller, request);
  }

  private SoapResponse revokeByUser(AccountACEInfo... aces) throws Exception {
    final var request = new RevokeRightsRequest();
    for (AccountACEInfo ace : aces) {
      request.addAce(ace);
    }
    return executeOnOwner(owner, request);
  }

  private SoapResponse getOwnerFolders() throws Exception {
    return executeOnOwner(grantee, new GetFolderRequest());
  }

  private SoapResponse executeOnOwner(Account caller, Object request) throws Exception {
    return getSoapClient()
        .newRequest()
        .setCaller(caller)
        .setRequestedAccount(owner)
        .setSoapBody(request)
        .execute();
  }

  private SoapResponse grantByAdmin(String right) throws Exception {
    return grantByAdmin(ownerSelector(), new RightModifierInfo(right));
  }

  private SoapResponse grantByAdmin(EffectiveRightsTargetSelector target, RightModifierInfo right)
      throws Exception {
    return getSoapClient()
        .executeSoap(admin, new GrantRightRequest(target, granteeSelector(), right));
  }

  private SoapResponse revokeByAdmin(String right) throws Exception {
    return getSoapClient()
        .executeSoap(
            admin,
            new RevokeRightRequest(ownerSelector(), granteeSelector(), new RightModifierInfo(right)));
  }

  private EffectiveRightsTargetSelector ownerSelector() {
    return new EffectiveRightsTargetSelector(SoapTargetType.account, TargetBy.id, owner.getId());
  }

  private GranteeSelector granteeSelector() {
    return new GranteeSelector(GranteeType.usr, GranteeBy.id, grantee.getId());
  }

  private String storedAce(String right) {
    return grantee.getId() + " usr " + right;
  }

  private Set<String> storedAces() throws ServiceException {
    final var stored = getProvisioning().get(AccountBy.id, owner.getId());
    getProvisioning().reload(stored);
    return stored.getMultiAttrSet(Provisioning.A_zimbraACE);
  }

  private static void assertSuccess(SoapResponse response) {
    assertEquals(HttpStatus.SC_OK, response.statusCode(), response.body());
  }

  private static void assertPermissionDenied(SoapResponse response) {
    assertEquals(HttpStatus.SC_UNPROCESSABLE_ENTITY, response.statusCode(), response.body());
    assertTrue(response.body().contains(ServiceException.PERM_DENIED), response.body());
  }
}
