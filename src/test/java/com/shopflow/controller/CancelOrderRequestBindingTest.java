package com.shopflow.controller;

import com.shopflow.entity.CancellationReason;
import com.shopflow.entity.Order;
import com.shopflow.exception.GlobalExceptionHandler;
import com.shopflow.service.OrderPlacementService;
import com.shopflow.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * How POST /orders/{id}/cancel reads its optional body (SHOP-202): the HTTP binding, through the
 * real controller and exception handler, with the service mocked. Security is not part of this
 * test; the caller is supplied as the request principal.
 */
class CancelOrderRequestBindingTest {

    private OrderService orderService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        orderService = mock(OrderService.class);
        mvc = MockMvcBuilders
                .standaloneSetup(new OrderController(orderService, mock(OrderPlacementService.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        // Whatever reason the controller passes, answer with an order cancelled for that reason.
        given(orderService.cancelOrder(anyInt(), anyString(), any())).willAnswer(call -> {
            Order order = new Order();
            ReflectionTestUtils.setField(order, "id", (int) call.getArgument(0));
            order.setOrderItems(List.of());
            order.cancel(call.getArgument(2), java.time.Instant.now());
            return order;
        });
    }

    private static MockHttpServletRequestBuilder cancel() {
        return post("/orders/42/cancel").principal(new UsernamePasswordAuthenticationToken(
                "alice", null, List.of(new SimpleGrantedAuthority("ROLE_Customer"))));
    }

    @Test
    void noBodyMeansCustomerRequest() throws Exception {
        mvc.perform(cancel())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("CUSTOMER_REQUEST"));
        verify(orderService).cancelOrder(42, "alice", CancellationReason.CUSTOMER_REQUEST);
    }

    @Test
    void anEmptyObjectMeansCustomerRequest() throws Exception {
        mvc.perform(cancel().contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
        verify(orderService).cancelOrder(42, "alice", CancellationReason.CUSTOMER_REQUEST);
    }

    @Test
    void anExplicitNullMeansCustomerRequest() throws Exception {
        mvc.perform(cancel().contentType(MediaType.APPLICATION_JSON).content("{\"reason\": null}"))
                .andExpect(status().isOk());
        verify(orderService).cancelOrder(42, "alice", CancellationReason.CUSTOMER_REQUEST);
    }

    @Test
    void aGivenReasonIsPassedThroughAndReturned() throws Exception {
        mvc.perform(cancel().contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"OUT_OF_STOCK\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancelReason").value("OUT_OF_STOCK"));
        verify(orderService).cancelOrder(42, "alice", CancellationReason.OUT_OF_STOCK);
    }

    @Test
    void anUnknownReasonIsA400ThatListsTheAcceptedValues() throws Exception {
        mvc.perform(cancel().contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"Ordered the wrong size\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(allOf(
                        containsString("CUSTOMER_REQUEST"),
                        containsString("OUT_OF_STOCK"),
                        containsString("FRAUD_SUSPECTED"))));
        verify(orderService, never()).cancelOrder(anyInt(), anyString(), any());
    }

    @Test
    void namesAreCaseSensitive() throws Exception {
        mvc.perform(cancel().contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"out_of_stock\"}"))
                .andExpect(status().isBadRequest());
    }
}
