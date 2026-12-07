package io.reqlith.spectest

/** The cart specification from the verification editor design, with every section kind. */
object SpecSamples {
    val CART = """
        spec "Cart: discounts and shipping" version 0.5

        intent:
          Discounts and free shipping for the cart.
          Prices in EUR.

        # Rules hold in every state that contains their paths.
        rule discount-tiers covers REQ-101:
          if cart.subtotal >= 500 EUR and customer.tier in [GOLD, PLATINUM]
          then order.discount == cart.subtotal * 0.1 within 0.01 EUR
          else order.discount <= cart.subtotal * 0.05
          order.discount >= 0 EUR

        rule free-shipping covers REQ-102, REQ-103:
          if cart.subtotal >= 200 EUR and not cart.oversized == true
          then order.shipping == 0 EUR

        rule totals-consistent covers REQ-104:
          order.total == cart.subtotal - order.discount + order.shipping within 0.01 EUR

        example "Gold customer with a large cart" covers discount-tiers, free-shipping:
          given:
            customer.tier = GOLD
            customer.country = "PL"
            cart.subtotal = 600 EUR
            cart.oversized = false
            shipping.free-countries = ["PL", "DE", "CZ"]
          when:
            add the customer's cart to checkout   # kept: free text
            confirm the order
          expect:
            order.discount == 60 EUR
            order.total == 540 EUR within 0.01 EUR
            order.status == CONFIRMED
            customer.loyaltyPoints changed
            if order.coupon-code exists
            then order.discount >= 60 EUR

        example "Free shipping threshold" covers free-shipping, REQ-102:
          given:
            customer.tier = STANDARD
            shipping.base-rate = 15 EUR
          when:
            check out a cart worth <cart.subtotal> (oversized: <cart.oversized>)
          cases:
            | cart.subtotal | cart.oversized || order.shipping | order.discount |
            | 199.99 EUR | false || 15 EUR | * |   # just below the threshold
            | 200 EUR | false || 0 EUR | * |
            | 450 EUR | true || 15 EUR | 0 EUR |   # oversized never ships free

        probe discount-boundary covers discount-tiers:
          given:
            customer.country = "PL"
          when:
            check out the cart
          vary cart.subtotal around 500 EUR by 1 EUR step 0.5 EUR
          vary customer.tier in [STANDARD, SILVER, GOLD, PLATINUM]
          check rules discount-tiers, totals-consistent
          check order.discount >= 0 EUR and order.total > 0 EUR
    """.trimIndent()

    /** A minimal valid document with [body] as its only section(s). */
    fun spec(body: String) = "spec \"Test\"\n" + body.trimIndent() + "\n"
}
