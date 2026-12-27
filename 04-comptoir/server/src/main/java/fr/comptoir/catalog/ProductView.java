package fr.comptoir.catalog;

record ProductView(
    long id, String name, String category, String description, long priceCents, int stock, boolean active, long version) {}
