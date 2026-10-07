package com.shopflow.service;

import com.shopflow.entity.User;
import com.shopflow.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class UserService {

    private PasswordEncoder passwordEncoder;
    private UserRepository userRepository;

    public UserService(PasswordEncoder passwordEncoder, UserRepository userRepository) {
        this.passwordEncoder = passwordEncoder;
        this.userRepository = userRepository;
    }


    public User registerUser(String username, String rawPassword){

        String hashPassword = passwordEncoder.encode(rawPassword);

        User newUser = new User(username, hashPassword, "Customer");

       return userRepository.save(newUser);


    }
}
