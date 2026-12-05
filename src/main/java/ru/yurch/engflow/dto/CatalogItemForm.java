package ru.yurch.engflow.dto;

public class CatalogItemForm extends ru.yurch.engflow.model.CatalogItem {

    private Long manufacturerId = null;
    @jakarta.validation.constraints.Size(max = 255)
    private String newManufacturerName = null;
    @jakarta.validation.constraints.Size(max = 100)
    private String newManufacturerShortName = null;
    private java.util.List<ru.yurch.engflow.model.ItemSupplier> suppliers = new java.util.ArrayList<>();
    private java.util.List<Long> analogIds = new java.util.ArrayList<>();

    public Long getManufacturerId() {
        return manufacturerId;
    }

    public void setManufacturerId(Long value) {
        manufacturerId = value;
    }

    public String getNewManufacturerName() {
        return newManufacturerName;
    }

    public void setNewManufacturerName(String value) {
        newManufacturerName = value;
    }

    public String getNewManufacturerShortName() {
        return newManufacturerShortName;
    }

    public void setNewManufacturerShortName(String value) {
        newManufacturerShortName = value;
    }

    public java.util.List<ru.yurch.engflow.model.ItemSupplier> getSuppliers() {
        return suppliers;
    }

    public void setSuppliers(java.util.List<ru.yurch.engflow.model.ItemSupplier> value) {
        suppliers = value;
    }

    public java.util.List<Long> getAnalogIds() {
        return analogIds;
    }

    public void setAnalogIds(java.util.List<Long> value) {
        analogIds = value;
    }
}
