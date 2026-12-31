// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.mailbox.acl;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.AttributeCallback;
import com.zimbra.cs.account.Entry;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.generated.RightConsts;
import com.zimbra.cs.account.callback.CallbackContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Refuses any write of zimbraACE that would add a loginAs or -loginAs entry. Entries already
 * stored on the target can be kept or removed, so revoking grants and changing other rights
 * still work. Bound to zimbraACE in attrs.xml.
 */
public class LoginAsAceCallback extends AttributeCallback {

  private final Supplier<Provisioning> provisioning;

  /** Used by the attribute manager, which instantiates callbacks by reflection. */
  public LoginAsAceCallback() {
    this(Provisioning::getInstance);
  }

  LoginAsAceCallback(Supplier<Provisioning> provisioning) {
    this.provisioning = provisioning;
  }

  @Override
  public void preModify(
      CallbackContext context, String attrName, Object attrValue, Map attrsToModify, Entry entry)
      throws ServiceException {
    final List<String> loginAsWritten =
        acesBeingWritten(attrsToModify).stream().filter(LoginAsAceCallback::isLoginAs).toList();
    if (loginAsWritten.isEmpty()) {
      return;
    }
    final Set<AceKey> stored = storedAces(entry);
    for (String ace : loginAsWritten) {
      if (!stored.contains(AceKey.of(ace))) {
        throw ServiceException.PERM_DENIED(
            RightConsts.RT_loginAs + " can no longer be granted, it can only be revoked");
      }
    }
  }

  @Override
  public void postModify(CallbackContext context, String attrName, Entry entry) {
    // nothing to do after the write
  }

  /**
   * @param ace a zimbraACE value: grantee, grantee type and right, separated by spaces, with an
   *     optional modifier character before the right
   * @return true if the value grants or denies loginAs
   */
  static boolean isLoginAs(String ace) {
    return RightConsts.RT_loginAs.equalsIgnoreCase(AceKey.of(ace).rightName());
  }

  /**
   * Reads the stored values from the LDAP master: a cached entry may still hold a grant revoked
   * on another node, which would otherwise be accepted again.
   */
  private Set<AceKey> storedAces(Entry entry) throws ServiceException {
    if (entry == null) {
      return Set.of();
    }
    provisioning.get().reload(entry, true);
    return entry.getMultiAttrSet(Provisioning.A_zimbraACE).stream()
        .map(AceKey::of)
        .collect(Collectors.toSet());
  }

  private static List<String> acesBeingWritten(Map<?, ?> attrsToModify) {
    final List<String> aces = new ArrayList<>();
    for (Map.Entry<?, ?> attr : attrsToModify.entrySet()) {
      if (isAddOrReplaceOfAces(String.valueOf(attr.getKey()))) {
        aces.addAll(values(attr.getValue()));
      }
    }
    return aces;
  }

  private static boolean isAddOrReplaceOfAces(String key) {
    final String name = key.startsWith("+") ? key.substring(1) : key;
    return Provisioning.A_zimbraACE.equalsIgnoreCase(name);
  }

  private static List<String> values(Object value) {
    if (value == null) {
      return List.of();
    }
    if (value instanceof Object[] array) {
      return Arrays.stream(array).map(String::valueOf).toList();
    }
    if (value instanceof Collection<?> collection) {
      return collection.stream().map(String::valueOf).toList();
    }
    return List.of(String.valueOf(value));
  }

  /**
   * A zimbraACE value split into its parts. Grantee, grantee type and right compare without case,
   * as LDAP does; the password of a guest and the access key of a key grantee compare exactly.
   */
  record AceKey(String grantee, String secret, String granteeType, String right) {

    static AceKey of(String ace) {
      final String value = ace.trim();
      final int rightStart = value.lastIndexOf(' ');
      final int typeStart = rightStart <= 0 ? -1 : value.lastIndexOf(' ', rightStart - 1);
      final String right = value.substring(rightStart + 1);
      final String type = typeStart < 0 ? "" : value.substring(typeStart + 1, rightStart);
      final String grantee = typeStart < 0 ? "" : value.substring(0, typeStart).trim();
      final boolean hasSecret = type.equalsIgnoreCase("gst") || type.equalsIgnoreCase("key");
      final int secretStart = hasSecret ? grantee.indexOf(':') : -1;
      return new AceKey(
          lower(secretStart < 0 ? grantee : grantee.substring(0, secretStart)),
          secretStart < 0 ? "" : grantee.substring(secretStart + 1),
          lower(type),
          lower(right));
    }

    String rightName() {
      return right.isEmpty() || Character.isLetter(right.charAt(0)) ? right : right.substring(1);
    }

    private static String lower(String s) {
      return s.toLowerCase(Locale.ROOT);
    }
  }
}
