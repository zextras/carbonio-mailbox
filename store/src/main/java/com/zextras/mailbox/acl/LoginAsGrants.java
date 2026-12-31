// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.acl;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.AttributeClass;
import com.zimbra.cs.account.Entry;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.ACLUtil;
import com.zimbra.cs.account.accesscontrol.TargetType;
import com.zimbra.cs.account.accesscontrol.TargetTypeLookup;
import com.zimbra.cs.account.accesscontrol.ZimbraACE;
import com.zimbra.cs.account.accesscontrol.generated.RightConsts;
import com.zimbra.cs.account.ldap.LdapProv;
import com.zimbra.cs.ldap.IAttributes;
import com.zimbra.cs.ldap.SearchLdapOptions.SearchLdapVisitor;
import com.zimbra.soap.type.TargetBy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Finds and revokes loginAs grants stored in LDAP, on every kind of entry that can hold one.
 * loginAs can no longer be granted (see {@link LoginAsAceCallback}); this is how administrators
 * find the grants created before and remove them.
 */
public class LoginAsGrants {

  /**
   * Object class of each kind of entry searched. Calendar resources come before accounts: their
   * entries also carry the account class.
   */
  private static final Map<TargetType, String> SEARCHED_TARGET_TYPES = searchedTargetTypes();

  private final Supplier<Provisioning> provisioning;

  public LoginAsGrants(Supplier<Provisioning> provisioning) {
    this.provisioning = provisioning;
  }

  /** A loginAs or -loginAs grant and the entry it is stored on. */
  public record LoginAsGrant(TargetType targetType, Entry target, ZimbraACE ace) {

    /**
     * @return target, grantee, grantee type and right, for logs and the audit tool
     */
    public String describe() {
      return String.format(
          "target: %s %s, grantee: %s (%s), grantee type: %s, right: %s",
          targetType.getCode(),
          target.getLabel(),
          granteeName(),
          ace.getGrantee(),
          ace.getGranteeType().getCode(),
          (ace.deny() ? "-" : "") + RightConsts.RT_loginAs);
    }

    private String granteeName() {
      final String name = ace.getGranteeDisplayName();
      return name == null || name.isEmpty() ? ace.getGrantee() : name;
    }
  }

  /**
   * @return every loginAs and -loginAs grant found in LDAP
   * @throws ServiceException if the directory cannot be searched
   */
  public List<LoginAsGrant> find() throws ServiceException {
    final List<LoginAsGrant> grants = new ArrayList<>();
    final Set<String> visitedDns = new HashSet<>();
    for (TargetType targetType : SEARCHED_TARGET_TYPES.keySet()) {
      for (Map.Entry<String, String> found : entriesWithLoginAs(targetType).entrySet()) {
        if (visitedDns.add(found.getKey())) {
          grants.addAll(grantsOn(targetType, found.getValue()));
        }
      }
    }
    return grants;
  }

  /**
   * Removes the grant from the entry it is stored on.
   *
   * @param grant a grant returned by {@link #find()}
   * @throws ServiceException if the entry cannot be modified
   */
  public void revoke(LoginAsGrant grant) throws ServiceException {
    ACLUtil.revokeRight(provisioning.get(), grant.target(), Set.of(grant.ace()));
  }

  /**
   * @return distinguished name to zimbraId (null for entries without one, such as the global
   *     config) of the entries of this type whose zimbraACE may hold loginAs
   */
  private Map<String, String> entriesWithLoginAs(TargetType targetType) throws ServiceException {
    final Provisioning prov = provisioning.get();
    final String base = TargetTypeLookup.getSearchBase(prov, targetType);
    final String filter =
        "(&(objectClass="
            + SEARCHED_TARGET_TYPES.get(targetType)
            + ")("
            + Provisioning.A_zimbraACE
            + "=*"
            + RightConsts.RT_loginAs
            + "))";
    final Map<String, String> found = new LinkedHashMap<>();
    ((LdapProv) prov)
        .searchLdapOnMaster(
            base,
            filter,
            new String[] {Provisioning.A_zimbraId},
            new SearchLdapVisitor() {
              @Override
              public void visit(String dn, Map<String, Object> attrs, IAttributes ldapAttrs) {
                found.put(dn, (String) attrs.get(Provisioning.A_zimbraId));
              }
            });
    return found;
  }

  private static Map<TargetType, String> searchedTargetTypes() {
    final Map<TargetType, String> objectClasses = new LinkedHashMap<>();
    objectClasses.put(TargetType.calresource, AttributeClass.OC_zimbraCalendarResource);
    objectClasses.put(TargetType.account, AttributeClass.OC_zimbraAccount);
    objectClasses.put(TargetType.dl, AttributeClass.OC_zimbraDistributionList);
    objectClasses.put(TargetType.group, AttributeClass.OC_zimbraGroup);
    objectClasses.put(TargetType.domain, AttributeClass.OC_zimbraDomain);
    objectClasses.put(TargetType.cos, AttributeClass.OC_zimbraCOS);
    objectClasses.put(TargetType.server, AttributeClass.OC_zimbraServer);
    objectClasses.put(TargetType.config, AttributeClass.OC_zimbraGlobalConfig);
    objectClasses.put(TargetType.global, AttributeClass.OC_zimbraAclTarget);
    return objectClasses;
  }

  private List<LoginAsGrant> grantsOn(TargetType targetType, String targetId) {
    final List<LoginAsGrant> grants = new ArrayList<>();
    try {
      final Entry target =
          TargetTypeLookup.lookupTarget(provisioning.get(), targetType, TargetBy.id, targetId, false);
      if (target == null) {
        return grants;
      }
      final List<ZimbraACE> aces = ACLUtil.getAllACEs(target);
      if (aces == null) {
        return grants;
      }
      for (ZimbraACE ace : aces) {
        if (RightConsts.RT_loginAs.equals(ace.getRight().getName())) {
          grants.add(new LoginAsGrant(targetType, target, ace));
        }
      }
    } catch (ServiceException e) {
      ZimbraLog.acl.warn("Unable to read the grants of %s %s", targetType.getCode(), targetId, e);
    }
    return grants;
  }
}
