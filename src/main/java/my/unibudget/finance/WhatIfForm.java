package my.unibudget.finance;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import my.unibudget.common.Money;

public class WhatIfForm {

    @NotBlank
    @Size(max = 80)
    private String item;

    @NotBlank
    @Pattern(regexp = Money.INPUT_PATTERN, message = "Enter an amount like 180.00")
    private String price;

    public String getItem() { return item; }
    public void setItem(String item) { this.item = item; }
    public String getPrice() { return price; }
    public void setPrice(String price) { this.price = price; }
}
