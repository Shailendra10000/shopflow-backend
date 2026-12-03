package com.shopflow.repository;

import com.shopflow.entity.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<Order, Integer> {

      // existing: all orders (admin list)
      @Query("SELECT DISTINCT o FROM Order o JOIN FETCH o.orderItems oi JOIN FETCH oi.product")
      List<Order> findAllWithProducts();

      // existing: my orders
      @Query("SELECT DISTINCT o FROM Order o JOIN FETCH o.orderItems oi JOIN FETCH oi.product WHERE o.user.username = :username")
      List<Order> findByUsernameWithProducts(@Param("username") String username);

      // NEW: one order, only if it belongs to this user
      @Query("SELECT DISTINCT o FROM Order o LEFT JOIN FETCH o.orderItems oi LEFT JOIN FETCH oi.product " +
              "WHERE o.id = :id AND o.user.username = :username")
      Optional<Order> findByIdAndUsernameWithProducts(@Param("id") Integer id,
                                                      @Param("username") String username);

      // NEW: one order, any owner (for ADMIN)
      @Query("SELECT DISTINCT o FROM Order o LEFT JOIN FETCH o.orderItems oi LEFT JOIN FETCH oi.product " +
              "WHERE o.id = :id")
      Optional<Order> findByIdWithProducts(@Param("id") Integer id);
}