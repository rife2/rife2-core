/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rifetestmodels;

import rife.validation.ConstrainedProperty;
import rife.validation.MetaData;

import java.util.List;

// two relationships to several, whose classes are only known from their
// generic types
public class MMShelf extends MetaData {
    private Integer id_;
    private String name_;
    private List<MMBook> books_;
    private List<MMPlant> plants_;

    public void activateMetaData() {
        addConstraint(new ConstrainedProperty("id").identifier(true));
        addConstraint(new ConstrainedProperty("books").manyToMany());
        addConstraint(new ConstrainedProperty("plants").manyToMany());
    }

    public void setId(Integer id) { id_ = id; }
    public Integer getId() { return id_; }
    public void setName(String name) { name_ = name; }
    public String getName() { return name_; }
    public void setBooks(List<MMBook> books) { books_ = books; }
    public List<MMBook> getBooks() { return books_; }
    public void setPlants(List<MMPlant> plants) { plants_ = plants; }
    public List<MMPlant> getPlants() { return plants_; }
}
