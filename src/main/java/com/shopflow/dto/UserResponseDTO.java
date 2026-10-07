package com.shopflow.dto;

public class UserResponseDTO {

    private int id;
    private String Username;
    private  String role;

    public UserResponseDTO(int id, String username, String role) {
        this.id = id;
        Username = username;
        this.role = role;
    }

    public int getId() {
        return id;
    }

    public String getUsername() {
        return Username;
    }

    public String getRole() {
        return role;
    }
}
