package fr.comptoir.account;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

@Entity
public class Account {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  private String email;
  private String name;
  private String passwordHash;
  private boolean admin;

  protected Account() {}

  Account(String email, String name, String passwordHash, boolean admin) {
    this.email = email;
    this.name = name;
    this.passwordHash = passwordHash;
    this.admin = admin;
  }

  String passwordHash() {
    return passwordHash;
  }

  public CurrentUser toUser() {
    return new CurrentUser(id, email, name, admin);
  }
}
