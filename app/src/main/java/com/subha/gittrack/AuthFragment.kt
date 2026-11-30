package com.subha.gittrack

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.messaging.FirebaseMessaging
import com.subha.gittrack.databinding.FragmentAuthBinding

class AuthFragment : Fragment() {

    private var _binding: FragmentAuthBinding? = null
    private val binding get() = _binding!!

    private lateinit var auth: FirebaseAuth
    private lateinit var googleSignInClient: GoogleSignInClient
    private var heartAnimator: ObjectAnimator? = null

    private val signInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            val idToken = account?.idToken
            if (idToken != null) {
                firebaseAuthWithGoogle(idToken)
            } else {
                _binding?.btnGoogleSignIn?.isEnabled = true
                Toast.makeText(requireContext(), "Sign in failed.", Toast.LENGTH_SHORT).show()
            }
        } catch (e: ApiException) {
            _binding?.btnGoogleSignIn?.isEnabled = true
            Log.w("AUTH_DEBUG", "Google sign in failed", e)
            Toast.makeText(requireContext(), "Sign in cancelled or failed.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAuthBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        auth = FirebaseAuth.getInstance()

        // If user is already signed in, hide login UI immediately and jump to Home
        if (auth.currentUser != null) {
            binding.root.visibility = View.INVISIBLE
            navigateToHome()
            return
        }

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(getString(R.string.my_web_client_id))
            .requestEmail()
            .build()

        googleSignInClient = GoogleSignIn.getClient(requireActivity(), gso)

        binding.btnGoogleSignIn.setOnClickListener {
            binding.btnGoogleSignIn.isEnabled = false
            signInLauncher.launch(googleSignInClient.signInIntent)
        }

        startHeartAnimation()
    }

    private fun startHeartAnimation() {
        heartAnimator = ObjectAnimator.ofPropertyValuesHolder(
            binding.tvHeart,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.4f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.4f)
        ).apply {
            duration = 400
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
        }

        binding.tvHeart.post {
            _binding?.let { safeBinding ->
                safeBinding.tvHeart.pivotX = safeBinding.tvHeart.width / 2f
                safeBinding.tvHeart.pivotY = safeBinding.tvHeart.height / 2f
                heartAnimator?.start()
            }
        }
    }

    private fun firebaseAuthWithGoogle(idToken: String) {
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        auth.signInWithCredential(credential)
            .addOnCompleteListener(requireActivity()) { task ->
                if (!isAdded) return@addOnCompleteListener

                if (task.isSuccessful) {
                    val user = auth.currentUser
                    Toast.makeText(requireContext(), "Welcome, ${user?.email}!", Toast.LENGTH_SHORT).show()
                    FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                        GitTrackRepository.saveFcmTokenToFirestore(token)
                    }
                    navigateToHome()
                } else {
                    _binding?.btnGoogleSignIn?.isEnabled = true
                    Toast.makeText(requireContext(), "Authentication Failed.", Toast.LENGTH_SHORT).show()
                }
            }
    }

    private fun navigateToHome() {
        val navController = findNavController()
        if (navController.currentDestination?.id == R.id.authFragment) {
            navController.navigate(R.id.action_authFragment_to_homeFragment)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        heartAnimator?.cancel()
        heartAnimator = null
        _binding = null
    }
}