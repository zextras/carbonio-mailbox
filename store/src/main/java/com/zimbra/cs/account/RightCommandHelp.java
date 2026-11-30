package com.zimbra.cs.account;

class RightCommandHelp implements CommandHelp {
  boolean secretPossible;
  boolean modifierPossible;

  RightCommandHelp(boolean secretPossible, boolean modifierPossible) {
    this.secretPossible = secretPossible;
    this.modifierPossible = modifierPossible;
  }

  @Override
  public String getExtraHelp() {
    return ProvUtil.helpRIGHTCommand(secretPossible, modifierPossible);
  }
}
